package nz.adjmunro.toolbelt.projectpaths

import com.intellij.openapi.util.TextRange
import com.intellij.psi.ElementManipulators
import com.intellij.psi.PsiElement
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtLiteralStringTemplateEntry
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.KtValueArgumentList
import org.jetbrains.plugins.groovy.lang.psi.api.statements.arguments.GrArgumentList
import org.jetbrains.plugins.groovy.lang.psi.api.statements.arguments.GrNamedArgument
import org.jetbrains.plugins.groovy.lang.psi.api.statements.blocks.GrClosableBlock
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.GrMethodCall
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.GrReferenceExpression
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.literals.GrLiteral
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.literals.GrString

internal enum class CallKind {
    /** `project(":a")` and `evaluationDependsOn(":a")`, which fail on an unknown path. */
    PROJECT,

    /** `findProject(":a")`, which is how a script asks whether a path exists, so never flag it. */
    LOOKUP,

    /** `include(":a")` in a settings script, which creates the project. */
    INCLUDE,
}

/** A string in a Gradle script that names a project. */
internal class PathLiteral(
    val element: PsiElement,
    val value: String,
    val kind: CallKind,
    /** `rootProject.project("a")` and anything in a settings script resolve a relative path against the root. */
    private val fromRoot: Boolean,
    /** Inside `subprojects { }` and the like, a relative path means something we can't know. */
    private val inOtherProjectBlock: Boolean,
    /**
     * Whether this is surely Gradle's own call. Plenty of other things have a `project("KEY")`, so a
     * path without a colon only counts inside `dependencies { }` or on a project receiver.
     */
    val isCertain: Boolean,
) {
    val contentRange: TextRange
        get() = ElementManipulators.getValueTextRange(element)

    val isRelative: Boolean
        get() = kind != CallKind.INCLUDE && !value.startsWith(":")

    /** The base a relative path starts from, or null when it can't be told. */
    fun base(currentProject: String?): String? = when {
        fromRoot -> ":"
        inOtherProjectBlock -> null
        else -> currentProject
    }

    /** The full Gradle path, such as `:a:b`, or null for an empty or unresolvable one. */
    fun absolutePath(currentProject: String?): String? {
        if (value.isEmpty()) return null
        val full = when {
            value.startsWith(":") -> value
            kind == CallKind.INCLUDE -> ":$value"
            else -> childPath(base(currentProject) ?: return null, value)
        }
        return full.trimEnd(':').ifEmpty { ":" }
    }
}

internal fun childPath(parent: String, name: String): String = if (parent == ":") ":$name" else "$parent:$name"

/** The path literal containing [element], which is usually the leaf under the caret. */
internal fun pathLiteralAround(element: PsiElement?, inSettings: Boolean): PathLiteral? {
    var current = element
    repeat(3) {
        val candidate = current ?: return null
        if (candidate is KtStringTemplateExpression || candidate is GrLiteral) return pathLiteral(candidate, inSettings)
        current = candidate.parent
    }
    return null
}

/**
 * Recognises a project path from the shape of the code alone. Nothing is resolved, because script
 * resolution is slow and is missing altogether before a Gradle sync.
 */
internal fun pathLiteral(element: PsiElement, inSettings: Boolean): PathLiteral? = when (element) {
    is KtStringTemplateExpression -> kotlinLiteral(element, inSettings)
    is GrLiteral -> groovyLiteral(element, inSettings)
    else -> null
}

private fun kotlinLiteral(string: KtStringTemplateExpression, inSettings: Boolean): PathLiteral? {
    val value = string.plainValue() ?: return null
    var expression: PsiElement = string
    var mapKey: String? = null

    // project(mapOf("path" to ":a"))
    val pair = string.parent as? KtBinaryExpression
    if (pair != null && pair.operationReference.text == "to" && pair.right == string) {
        val entry = pair.parent as? KtValueArgument ?: return null
        val map = (entry.parent as? KtValueArgumentList)?.parent as? KtCallExpression ?: return null
        if (map.calleeName() != "mapOf") return null
        mapKey = (pair.left as? KtStringTemplateExpression)?.plainValue() ?: return null
        expression = map
    }

    val argument = expression.parent as? KtValueArgument ?: return null
    val arguments = argument.parent as? KtValueArgumentList ?: return null
    val call = arguments.parent as? KtCallExpression ?: return null
    val receiver = (call.parent as? KtQualifiedExpression)?.takeIf { it.selectorExpression == call }
        ?.receiverExpression
    val argumentName = mapKey ?: argument.getArgumentName()?.asName?.asString()
    val index = arguments.arguments.indexOf(argument)

    // The names of the calls whose lambdas surround this one.
    val blocks = generateSequence(call.parent) { it.parent }
        .filterIsInstance<KtLambdaExpression>()
        .map { lambda ->
            generateSequence(lambda.parent) { it.parent }.take(3)
                .filterIsInstance<KtCallExpression>().firstOrNull()?.calleeName()
        }

    return classify(
        string, value, call.calleeName() ?: return null, argumentName, index, receiver?.text, inSettings, blocks,
    )
}

private fun groovyLiteral(literal: GrLiteral, inSettings: Boolean): PathLiteral? {
    if (literal is GrString && literal.injections.isNotEmpty()) return null
    val value = literal.value as? String ?: (literal as? GrString)?.allContentParts?.joinToString("") { it.text }
        ?: return null
    var argumentName: String? = null
    var arguments = literal.parent
    val named = arguments as? GrNamedArgument
    if (named != null) {
        argumentName = named.labelName ?: return null
        arguments = named.parent
    }
    val argumentList = arguments as? GrArgumentList ?: return null
    val call = argumentList.parent as? GrMethodCall ?: return null
    val invoked = call.invokedExpression as? GrReferenceExpression ?: return null
    val index = if (named != null) -1 else argumentList.expressionArguments.indexOf(literal)

    val blocks = generateSequence(call.parent) { it.parent }
        .filterIsInstance<GrClosableBlock>()
        .map { closure ->
            val owner = (closure.parent as? GrMethodCall) ?: (closure.parent?.parent as? GrMethodCall)
            (owner?.invokedExpression as? GrReferenceExpression)?.referenceName
        }

    return classify(
        literal, value, invoked.referenceName ?: return null, argumentName, index,
        invoked.qualifierExpression?.text, inSettings, blocks,
    )
}

private fun classify(
    element: PsiElement,
    value: String,
    callName: String,
    argumentName: String?,
    index: Int,
    receiver: String?,
    inSettings: Boolean,
    blocks: Sequence<String?>,
): PathLiteral? {
    val chain = receiver?.split('.')?.map { it.trim() }.orEmpty()
    // Someone else's `project` function, such as `foo.project("x")`.
    if (chain.any { it !in PROJECT_RECEIVERS }) return null
    val kind = when (callName) {
        "project", "evaluationDependsOn" -> CallKind.PROJECT
        "findProject" -> CallKind.LOOKUP
        // `include` also filters files, so it only counts in a settings script, and only outside blocks
        // such as `fileTree { }`, where it means the other thing.
        "include" -> CallKind.INCLUDE.takeIf {
            inSettings && chain.all { it == "this" || it == "settings" } && blocks.all { it in INCLUDE_BLOCKS }
        }
        else -> null
    } ?: return null
    val isPathArgument = if (kind == CallKind.INCLUDE) {
        // A project path has none of these, but a file pattern does.
        argumentName == null && value.none { it in "*?/" }
    } else {
        argumentName == "path" || argumentName == null && index == 0
    }
    if (!isPathArgument) return null
    val fromRoot = inSettings || chain.any { it == "rootProject" || it == "settings" }
    val isCertain = kind == CallKind.INCLUDE || value.startsWith(":") || chain.any { it != "this" } ||
        blocks.any { it == "dependencies" }
    return PathLiteral(
        element, value, kind, fromRoot,
        inOtherProjectBlock = !fromRoot && blocks.any { it in OTHER_PROJECT_BLOCKS },
        isCertain = isCertain,
    )
}

/** The text of a string without interpolation or escapes, neither of which belongs in a project path. */
internal fun KtStringTemplateExpression.plainValue(): String? =
    if (entries.all { it is KtLiteralStringTemplateEntry }) entries.joinToString("") { it.text } else null

internal fun KtCallExpression.calleeName(): String? =
    (calleeExpression as? KtNameReferenceExpression)?.getReferencedName()

private val PROJECT_RECEIVERS = setOf("this", "project", "rootProject", "settings", "dependencies")
private val OTHER_PROJECT_BLOCKS = setOf("subprojects", "allprojects", "childProjects", "project", "configure")
private val INCLUDE_BLOCKS = setOf("forEach", "forEachIndexed", "each", "eachWithIndex", "repeat", "times", "run")
