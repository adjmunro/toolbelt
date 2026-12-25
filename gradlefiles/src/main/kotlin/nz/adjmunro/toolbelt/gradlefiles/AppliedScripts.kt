package nz.adjmunro.toolbelt.gradlefiles

import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.GrMethodCall
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.GrReferenceExpression
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.literals.GrLiteral

/** One `apply(from = …)`. */
internal data class AppliedScript(
    /** The readable end of each string in it, so `"$rootDir/gradle/x.gradle"` gives `/gradle/x.gradle`. */
    val paths: List<String>,
    /** Whether the expression says that the path starts at the root of the build. */
    val fromRoot: Boolean,
) {
    val isRemote: Boolean get() = paths.any { "://" in it }

    /** The file it names, looked for in [root] and in [directories], in the order the expression suggests. */
    fun findIn(root: VirtualFile, directories: List<VirtualFile>): VirtualFile? {
        val places = (if (fromRoot) listOf(root) + directories else directories + root).distinct()
        return paths.firstNotNullOfOrNull { path ->
            val absolute = path.takeIf(FileUtil::isAbsolute)?.let(root.fileSystem::findFileByPath)
            val relative = path.trimStart('/')
            (sequenceOf(absolute) + places.asSequence().map { it.findFileByRelativePath(relative) })
                .firstOrNull { it != null && !it.isDirectory }
        }
    }
}

/** Every script that [file] applies. Read from the shape of the code, as nothing resolves before a sync. */
internal fun appliedScripts(file: PsiFile): List<AppliedScript> = CachedValuesManager.getCachedValue(file) {
    val text = file.viewProvider.contents
    // Most scripts apply none, and then they needn't be parsed.
    val found = if ("apply" in text && "from" in text) readAppliedScripts(file) else emptyList()
    CachedValueProvider.Result.create(found, file)
}

private fun readAppliedScripts(file: PsiFile): List<AppliedScript> =
    PsiTreeUtil.collectElements(file) { it is KtCallExpression || it is GrMethodCall }
        .flatMap { call ->
            when (call) {
                is KtCallExpression -> kotlinSources(call)
                is GrMethodCall -> groovySources(call)
                else -> emptyList()
            }
        }
        .map { source ->
            val strings = PsiTreeUtil.collectElements(source) { it is KtStringTemplateExpression || it is GrLiteral }
            AppliedScript(strings.map { readableEnd(it.text) }.filter { it.isNotEmpty() }, ROOT in source.text)
        }

private fun kotlinSources(call: KtCallExpression): List<PsiElement> {
    if (call.name() != "apply" || !isOnProject((call.parent as? KtQualifiedExpression)?.takeIf { it.selectorExpression == call }?.receiverExpression?.text)) {
        return emptyList()
    }
    // apply(from = "x")
    val named = call.valueArguments.filter { it.getArgumentName()?.asName?.asString() == "from" }.mapNotNull { it.getArgumentExpression() }
    // apply(mapOf("from" to "x"))
    val mapped = PsiTreeUtil.findChildrenOfType(call.valueArgumentList, KtBinaryExpression::class.java)
        .filter { it.operationReference.text == "to" && it.left?.text == "\"from\"" }.mapNotNull { it.right }
    // apply { from("x") }
    val inBlock = call.lambdaArguments.flatMap { PsiTreeUtil.findChildrenOfType(it, KtCallExpression::class.java) }
        .filter { it.name() == "from" }.mapNotNull { it.valueArguments.singleOrNull()?.getArgumentExpression() }
    return named + mapped + inBlock
}

private fun groovySources(call: GrMethodCall): List<PsiElement> {
    val invoked = call.invokedExpression as? GrReferenceExpression
    if (invoked?.referenceName != "apply" || !isOnProject(invoked.qualifierExpression?.text)) return emptyList()
    val named = call.namedArguments.filter { it.labelName == "from" }.mapNotNull { it.expression }
    val inBlock = call.closureArguments.flatMap { PsiTreeUtil.findChildrenOfType(it, GrMethodCall::class.java) }
        .filter { (it.invokedExpression as? GrReferenceExpression)?.referenceName == "from" }
        .mapNotNull { it.expressionArguments.singleOrNull() }
    return named + inBlock
}

private fun KtCallExpression.name(): String? = (calleeExpression as? KtNameReferenceExpression)?.getReferencedName()

/** Kotlin has an `apply` of its own, for anything at all. */
private fun isOnProject(receiver: String?): Boolean = receiver in setOf(null, "this", "project", "rootProject", "settings")

private const val ROOT = "root"

/** What comes after the last `$variable` or `${expression}` in a string, or all of it if it has none. */
private fun readableEnd(literal: String): String {
    val text = literal.trim('"', '\'')
    if ("://" in text) return text
    val variable = text.lastIndexOf('$')
    if (variable < 0) return text
    val rest = text.substring(variable + 1)
    return if (rest.startsWith("{")) rest.substringAfter('}', "") else rest.dropWhile { it.isLetterOrDigit() || it == '_' || it == '.' }
}
