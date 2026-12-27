package nz.adjmunro.toolbelt.catalogs

import com.intellij.codeInspection.InspectionManager
import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.LocalQuickFix
import com.intellij.codeInspection.ProblemDescriptor
import com.intellij.codeInspection.ProblemHighlightType
import com.intellij.modcommand.ModPsiUpdater
import com.intellij.modcommand.PsiUpdateModCommandQuickFix
import com.intellij.openapi.editor.Document
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.util.text.DateFormatUtil
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.plugins.groovy.lang.psi.GroovyFileBase

/** Shows in a build script what the last report of the Dependency Analysis plugin says about it. */
internal class DependencyFindingsInspection : LocalInspectionTool() {
    override fun runForWholeFile(): Boolean = true

    override fun checkFile(file: PsiFile, manager: InspectionManager, isOnTheFly: Boolean): Array<ProblemDescriptor>? {
        if (!CatalogsSettings.isOn { it.dependencyFindings } || file !is KtFile && file !is GroovyFileBase) return null
        val current = DependencyReports.getInstance(file.project).currentFor(file.virtualFile ?: return null) ?: return null
        if (current.report.advice.isEmpty()) return null
        val findings = DependencyFindings(file, current)
        return (findings.declared() + findings.missing()).map { finding ->
            manager.createProblemDescriptor(
                finding.element, "${finding.text} (Dependency Analysis, ${DateFormatUtil.formatDateTime(current.time)})",
                isOnTheFly, finding.fixes.toTypedArray(),
                if (finding.isUnused) ProblemHighlightType.LIKE_UNUSED_SYMBOL else ProblemHighlightType.GENERIC_ERROR_OR_WARNING,
            )
        }.toTypedArray()
    }
}

private class Finding(val element: PsiElement, val text: String, val fixes: List<LocalQuickFix>, val isUnused: Boolean = false)

private class DependencyFindings(private val script: PsiFile, private val current: CurrentReport) {
    private val dependencies = DeclaredDependencies.parse(script)
    private val names = DependencyNames(script, current.report.projectPath, current.build)
    private val advice = current.report.advice.groupBy { it.from }

    /** Lines that should go, or have another configuration. */
    fun declared(): List<Finding> = dependencies.all.filter { !it.asksForCapability }.flatMap { dependency ->
        val advice = advice[dependency.block.fullName(dependency.configuration)].orEmpty()
        if (advice.isEmpty()) return@flatMap emptyList()
        val ids = names.idsOf(dependency.argument)
        // A bundle can have several.
        advice.filter { it.dependency in ids }.groupBy({ it.to }, { it.dependency }).map { (to, found) ->
            finding(dependency, found, to, isAll = found.toSet() == ids.toSet())
        }
    }

    private fun finding(dependency: DeclaredDependency, found: List<DependencyId>, to: String?, isAll: Boolean): Finding {
        val what = found.joinToString(", ") + if (isAll) "" else ", from this bundle,"
        if (to == null) {
            val fixes = if (isAll) listOf(RemoveDependencyFix()) else emptyList()
            // It can still be used, and declared, somewhere else in the module.
            val text = what + (if (found.size == 1) " isn't" else " aren't") + " needed as '${dependency.configuration}'"
            return Finding(dependency.statement, text, fixes, isUnused = isAll)
        }
        val from = dependency.block.fullName(dependency.configuration)
        val inside = dependency.block.nameInside(to)
        val fixes = if (isAll && inside != null) listOf(ChangeConfigurationFix(inside)) else emptyList()
        val (old, new) = if (inside != null) dependency.configuration to inside else from to to
        val text = when {
            isApi(to) -> "$what is part of this module's API, so it should be '$new', not '$old'"
            isApi(from) -> "$what isn't part of this module's API, so it should be '$new', not '$old'"
            to.endsWith("ompileOnly") -> "$what could be '$new', not '$old'"
            else -> "$what should be '$new', not '$old'"
        }
        return Finding(dependency.configurationElement, text, fixes)
    }

    private fun isApi(configuration: String) = configuration == "api" || configuration.endsWith("Api")

    /** Whether the script has it by now, there or in `api`, which includes the others. */
    private fun isDeclared(dependency: DependencyId, configuration: String): Boolean {
        val enough = setOf(configuration, configuration.replace("implementation", "api").replace("Implementation", "Api"))
        return dependencies.all.any {
            !it.asksForCapability && it.block.fullName(it.configuration) in enough && dependency in names.idsOf(it.argument)
        }
    }

    /** What the code uses although only another dependency brings it. */
    fun missing(): List<Finding> {
        val byBlock = LinkedHashMap<DependenciesBlock, MutableList<MissingDependency>>()
        for (advice in advice[null].orEmpty()) {
            val to = advice.to ?: continue
            // The source set's own block if there is one, or else the one at the top, which knows all of them.
            val block = dependencies.blocks.firstOrNull { it.sourceSet.isNotEmpty() && it.nameInside(to) != null }
                ?: dependencies.blocks.firstOrNull { it.sourceSet.isEmpty() } ?: continue
            val inside = block.nameInside(to) ?: continue
            if (isDeclared(advice.dependency, to)) continue
            byBlock.getOrPut(block, ::ArrayList) += NewDependencies(script, dependencies.of(block), names).missing(advice, inside)
        }
        return byBlock.map { (block, missing) ->
            val fixes = missing.map { AddDependenciesFix(listOf(it)) }
            Finding(
                block.name, "Used in this module but not declared: ${missing.joinToString { it.dependency.toString() }}",
                if (missing.size > 1) listOf(AddDependenciesFix(missing)) + fixes else fixes,
            )
        }
    }
}

/** A line that a `dependencies` block needs. */
internal data class MissingDependency(val dependency: DependencyId, val configuration: String, val line: String)

/** Writes a dependency the way the script already does. */
private class NewDependencies(
    private val script: PsiFile, private val neighbours: List<DeclaredDependency>, private val names: DependencyNames,
) {
    private val isKotlin = script is KtFile
    private val quote = if (isKotlin || neighbours.any { it.argument.text.startsWith('"') }) '"' else '\''

    fun missing(advice: Advice, configuration: String): MissingDependency {
        val target = if (advice.dependency.isProject) project(advice.dependency) else library(advice)
        val argument = if (advice.dependency.onFixtures) "testFixtures($target)" else target
        // Without a plugins block, a Kotlin script has no functions for the configurations.
        val called = if (isKotlin && neighbours.isNotEmpty() && neighbours.all { it.hasQuotedConfiguration }) "\"$configuration\"" else configuration
        val hasBrackets = isKotlin || neighbours.isEmpty() || neighbours.any { it.statement.text.removePrefix(it.configurationElement.text).startsWith('(') }
        return MissingDependency(advice.dependency, configuration, if (hasBrackets) "$called($argument)" else "$called $argument")
    }

    private fun project(dependency: DependencyId): String =
        names.accessorOf(dependency.name, isKotlin)?.takeIf { neighbours.any { "projects." in it.argument.text } }?.let { accessor("projects.$it") }
            ?: "project($quote${dependency.name}$quote)"

    private fun accessor(names: String): String = if (isKotlin) Accessors.inKotlin(names.split('.')) else names

    private fun library(advice: Advice): String {
        val name = advice.dependency.name
        for (catalogName in CatalogFiles.namesFor(script)) {
            val catalog = CatalogFiles.find(script, catalogName)?.let(Catalog::of) ?: continue
            catalog.libraries.firstOrNull { it.coordinate.toString() == name }?.let { return accessor("$catalogName.${it.accessor}") }
        }
        return quote + listOfNotNull(name, advice.version).joinToString(":") + quote
    }
}

private class RemoveDependencyFix : PsiUpdateModCommandQuickFix() {
    override fun getFamilyName(): String = "Remove the unused dependency"

    override fun applyFix(project: Project, element: PsiElement, updater: ModPsiUpdater) {
        removeStatement(updater.document, element.textRange)
    }
}

private class ChangeConfigurationFix(private val configuration: String) : PsiUpdateModCommandQuickFix() {
    override fun getFamilyName(): String = "Change the configuration"
    override fun getName(): String = "Change to '$configuration'"

    override fun applyFix(project: Project, element: PsiElement, updater: ModPsiUpdater) {
        // `implementation`, or a string with that in it.
        val old = element.text.trim('"', '\'')
        val start = element.textRange.startOffset + element.text.indexOf(old)
        updater.document.replaceString(start, start + old.length, configuration)
    }
}

private class AddDependenciesFix(private val missing: List<MissingDependency>) : PsiUpdateModCommandQuickFix() {
    override fun getFamilyName(): String = "Declare the missing dependencies"
    override fun getName(): String = missing.singleOrNull()?.let { "Declare ${it.line}" } ?: "Declare all ${missing.size}"

    override fun applyFix(project: Project, element: PsiElement, updater: ModPsiUpdater) {
        val dependencies = DeclaredDependencies.parse(element.containingFile)
        val block = dependencies.blocks.firstOrNull { it.name.textRange == element.textRange } ?: return
        // The editor may not have noticed yet that this has been done.
        val present = dependencies.of(block).mapTo(HashSet()) { it.statement.text }
        val missing = missing.filter { it.line !in present }.ifEmpty { return }
        val lines = ScriptLines(updater.document, block.body)
        if (lines.isOneLine) return lines.addToOnlyLine(missing.map { it.line })

        val declared = dependencies.of(block).filter { it.isDirectlyInBlock }
        fun neighbourOf(configuration: String) = declared.lastOrNull { it.configuration == configuration }
            ?: declared.lastOrNull { isForTests(it.configuration) == isForTests(configuration) }
        missing.groupBy({ neighbourOf(it.configuration)?.statement }, { it.line }).entries
            // From the bottom up, as a new line moves everything below it.
            .sortedByDescending { (neighbour, _) -> neighbour?.textRange?.endOffset ?: Int.MAX_VALUE }
            .forEach { (neighbour, new) -> lines.add(new, neighbour?.textRange) }
    }

    private fun isForTests(configuration: String) = configuration.contains("test", ignoreCase = true)
}

/** Removes a statement with the line it is on, or only the statement if something else is on that line too. */
private fun removeStatement(document: Document, statement: TextRange) {
    val range = rangeToRemove(document, statement)
    document.deleteString(range.startOffset, range.endOffset)
}

private fun rangeToRemove(document: Document, statement: TextRange): TextRange {
    val text = document.immutableCharSequence
    val line = document.getLineNumber(statement.endOffset)
    val start = document.getLineStartOffset(document.getLineNumber(statement.startOffset))
    val before = text.subSequence(start, statement.startOffset)
    // A comment behind it is about it.
    if (before.isBlank() && isLastOnLine(document, statement.endOffset)) {
        return if (line + 1 < document.lineCount) TextRange(start, document.getLineStartOffset(line + 1))
        else TextRange((start - 1).coerceAtLeast(0), document.textLength)
    }
    fun skipBlanks(from: Int) = (from until text.length).firstOrNull { text[it] != ' ' && text[it] != '\t' } ?: text.length
    val next = skipBlanks(statement.endOffset)
    if (next < text.length && text[next] == ';') return TextRange(statement.startOffset, skipBlanks(next + 1))
    val semicolon = before.trimEnd().takeIf { it.endsWith(';') } ?: return TextRange(statement.startOffset, next)
    return TextRange(start + semicolon.length - 1, statement.endOffset)
}

/** Whether a statement that ends at [end] has nothing behind it on its line but a semicolon and comments that end there. */
private fun isLastOnLine(document: Document, end: Int): Boolean =
    ONLY_COMMENTS.matches(document.immutableCharSequence.subSequence(end, document.getLineEndOffset(document.getLineNumber(end))))

private const val BLOCK_COMMENT = """/\*(?:(?!\*/).)*\*/"""
private val ONLY_COMMENTS = Regex("""\s*;?\s*($BLOCK_COMMENT\s*)*(//.*)?""")
private val COMMENTS_BEHIND = Regex("""([ \t]*$BLOCK_COMMENT)*""")

/** Adds lines to a block, whose [body] includes its brackets, and leaves the others as they are. */
private class ScriptLines(private val document: Document, private val body: PsiElement) {
    private val block = body.textRange
    private val text get() = document.immutableCharSequence
    private val firstLine = document.getLineNumber(block.startOffset)
    val isOneLine: Boolean = firstLine == document.getLineNumber(block.endOffset)

    /** Right after the last thing in the block, or after its opening bracket. */
    private val end = (block.startOffset until block.endOffset - 1).last { !text[it].isWhitespace() } + 1

    fun addToOnlyLine(statements: List<String>) {
        val last = PsiTreeUtil.prevCodeLeaf(PsiTreeUtil.lastChild(body))
        val isSeparate = last == null || last.text == ";" || last.textRange.startOffset == block.startOffset
        document.insertString(end, (if (isSeparate) " " else "; ") + statements.joinToString("; ") + if (text[end].isWhitespace()) "" else " ")
    }

    /** Below [neighbour], or at the end of the block. Call it from the bottom up. */
    fun add(statements: List<String>, neighbour: TextRange?) {
        val at = when {
            neighbour == null -> end
            isLastOnLine(document, neighbour.endOffset) -> document.getLineEndOffset(document.getLineNumber(neighbour.endOffset))
            // Before a bracket, another statement or a comment that goes on, but after a comment about the neighbour.
            else -> neighbour.endOffset + (COMMENTS_BEHIND.matchAt(text, neighbour.endOffset)?.value?.length ?: 0)
        }
        val indent = indentOf(neighbour?.startOffset ?: end)
        document.insertString(at, statements.joinToString("") { "\n$indent$it" })
    }

    /** As deep as what is at [offset], unless that is on the line where the block begins. */
    private fun indentOf(offset: Int): String {
        val line = document.getLineNumber(offset)
        val indent = document.getLineStartOffset(line).let { text.subSequence(it, offset) }.takeWhile { it == ' ' || it == '\t' }.toString()
        return if (line != firstLine) indent else if ('\t' in indent) "$indent\t" else "$indent    "
    }
}
