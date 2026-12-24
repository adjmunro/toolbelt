package dev.toolbelt.projectpaths

import com.intellij.codeInsight.completion.CompletionConfidence
import com.intellij.codeInsight.completion.CompletionContributor
import com.intellij.codeInsight.completion.CompletionParameters
import com.intellij.codeInsight.completion.CompletionResultSet
import com.intellij.codeInsight.completion.CompletionType
import com.intellij.codeInsight.completion.InsertHandler
import com.intellij.codeInsight.completion.PrefixMatcher
import com.intellij.codeInsight.completion.impl.CamelHumpMatcher
import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.icons.AllIcons
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.util.ThreeState

/** The path literal the caret is inside, and the text typed so far. */
private fun literalAtCaret(position: PsiElement, offset: Int, file: PsiFile): Pair<PathLiteral, String>? {
    val literal = pathLiteralAround(position, isSettingsScript(file.name)) ?: return null
    val start = literal.element.textRange.startOffset
    val content = literal.contentRange
    val caret = offset - start
    if (caret < content.startOffset || caret > content.endOffset) return null
    return literal to literal.element.text.substring(content.startOffset, caret)
}

class ProjectPathCompletionContributor : CompletionContributor(), DumbAware {
    override fun fillCompletionVariants(parameters: CompletionParameters, result: CompletionResultSet) {
        if (parameters.completionType != CompletionType.BASIC) return
        val file = parameters.originalFile
        val (literal, typed) = literalAtCaret(parameters.position, parameters.offset, file) ?: return
        val context = scriptContext(file) ?: return

        val items = if (literal.kind == CallKind.INCLUDE) {
            includeItems(file, context, literal)
        } else {
            context.view.projects.filterKeys { it != ":" }.map { (path, entry) -> item(path, context.view, entry.dir) }
        }
        if (items.isEmpty()) return

        result.withPrefixMatcher(SegmentPrefixMatcher(typed)).addAllElements(items)
        // Nothing else belongs inside a project path. Without this the Android plugin adds hundreds of
        // Maven coordinates, and the Groovy plugin offers the same paths again a segment at a time.
        result.stopHere()
    }

    /** What could be included: module directories that aren't yet, and known paths this script lacks. */
    private fun includeItems(file: PsiFile, context: ScriptContext, editing: PathLiteral): List<LookupElement> {
        val view = context.view
        val editingOffset = editing.element.textRange.startOffset
        val written = includeLiterals(file)
            .filter { it.element.textRange.startOffset != editingOffset }
            .mapNotNullTo(HashSet()) { it.absolutePath(null) }
        val candidates = LinkedHashMap<String, String>()
        // A directory that isn't there would be the half-typed path itself, among others.
        view.projects.filter { (path, entry) -> path != ":" && view.directoryOf(entry) != null }
            .forEach { (path, entry) -> candidates[path] = entry.dir }
        moduleDirectories(view.root).forEach { dir ->
            val relative = VfsUtilCore.getRelativePath(dir, view.root) ?: return@forEach
            val alreadyUsed = view.projects.values.any { FileUtil.pathsEqual(it.dir, dir.path) }
            if (!alreadyUsed) candidates.putIfAbsent(":" + relative.replace('/', ':'), dir.path)
        }
        return candidates.filterKeys { it !in written }.map { (path, dir) -> item(path, view, dir) }
    }

    private fun item(path: String, view: BuildView, dir: String): LookupElement {
        val relative = FileUtil.getRelativePath(view.root.path, dir, '/')
        // Only worth showing when the directory is not where the path suggests.
        val typeText = relative?.takeIf { it != path.removePrefix(":").replace(':', '/') }
        return LookupElementBuilder.create(path)
            .withIcon(AllIcons.Nodes.Module)
            .withTypeText(typeText)
            .withInsertHandler(REPLACE_REST_OF_STRING)
    }
}

/** Completion has replaced what was before the caret, so remove what's left of the old path after it. */
private val REPLACE_REST_OF_STRING = InsertHandler<LookupElement> { context, _ ->
    context.commitDocument()
    val element = context.file.findElementAt(context.startOffset) ?: return@InsertHandler
    val inSettings = isSettingsScript(context.file.name)
    val literal = pathLiteralAround(element, inSettings) ?: return@InsertHandler
    val text = literal.element.text
    // Without a closing quote the "string" runs on into the code after it.
    if (text.length < 2 || text.last() != text.first()) return@InsertHandler
    val end = literal.element.textRange.startOffset + literal.contentRange.endOffset
    if (end > context.tailOffset) context.document.deleteString(context.tailOffset, end)
}

/** Matches what was typed against the start of any segment, so `log` finds `:feature:login`. */
private class SegmentPrefixMatcher(prefix: String) : PrefixMatcher(prefix) {
    private val camelHumps = CamelHumpMatcher(prefix.removePrefix(":"), false)

    override fun prefixMatches(name: String): Boolean =
        name.indices.any { (it == 0 || name[it - 1] == ':') && camelHumps.prefixMatches(name.substring(it)) }

    override fun cloneWithPrefix(prefix: String): PrefixMatcher = SegmentPrefixMatcher(prefix)
}

/** Directories with a build script, leaving out other builds and anything generated. */
private fun moduleDirectories(root: VirtualFile, depth: Int = 4): Sequence<VirtualFile> = sequence {
    if (depth == 0) return@sequence
    for (dir in root.children) {
        ProgressManager.checkCanceled()
        val name = dir.name
        if (!dir.isDirectory || name.startsWith(".") || name in SKIPPED_DIRECTORIES) continue
        if (settingsFileIn(dir) != null) continue
        if (dir.findChild("build.gradle.kts") != null || dir.findChild("build.gradle") != null) yield(dir)
        yieldAll(moduleDirectories(dir, depth - 1))
    }
}

private val SKIPPED_DIRECTORIES = setOf("build", "src", "buildSrc", "node_modules", "gradle")

/** Lets the list open as you type. String literals don't get one by default. */
class ProjectPathCompletionConfidence : CompletionConfidence() {
    override fun shouldSkipAutopopup(editor: Editor, contextElement: PsiElement, psiFile: PsiFile, offset: Int): ThreeState {
        literalAtCaret(contextElement, offset, psiFile) ?: return ThreeState.UNSURE
        return if (scriptContext(psiFile) != null) ThreeState.NO else ThreeState.UNSURE
    }
}
