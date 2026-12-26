package nz.adjmunro.toolbelt.gradlemodel.script

import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPropertyDelegate
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.KtValueArgumentList
import org.jetbrains.plugins.groovy.lang.psi.api.statements.arguments.GrArgumentList
import org.jetbrains.plugins.groovy.lang.psi.api.statements.blocks.GrClosableBlock
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.GrMethodCall
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.GrReferenceExpression
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.literals.GrLiteral

/** What of a module something belongs to. Tests can go in circles, and what tests share is passed on only to other tests. */
internal enum class Part { MAIN, FIXTURES, TEST }

/** How a build script names a project. */
internal data class ProjectReference(val text: String, private val kind: Kind) {
    enum class Kind { PATH, CHILD_PATH, ACCESSOR }

    /** The full path, if it can be told. [accessors] has the path for each `core.network` in `projects.core.network`. */
    fun path(ownPath: String, accessors: Map<String, String>): String? = when (kind) {
        Kind.PATH -> text
        Kind.CHILD_PATH -> childPath(ownPath, text)
        Kind.ACCESSOR -> accessors[text]
    }
}

internal data class ScriptDependency(
    /** The project whose dependency it is, if that isn't the script's own. */
    val from: ProjectReference?,
    val part: Part,
    val to: ProjectReference,
    /** Whether it asks for the test fixtures of [to]. */
    val onFixtures: Boolean,
)

/**
 * What a build script says about other projects, without running it. Only a plain `implementation(project(":a"))` and the
 * like count as a dependency. What a loop or a function adds is left to the sync.
 */
internal data class BuildScript(
    val dependencies: Set<ScriptDependency>,
    /** Every project it names, for whatever reason. */
    val mentions: Set<ProjectReference>,
    /** Those it names inside `subprojects { }` and the like. */
    val mentionsForOthers: Set<ProjectReference>,
) {
    companion object {
        val EMPTY = BuildScript(emptySet(), emptySet(), emptySet())

        fun parse(file: PsiFile): BuildScript {
            val text = file.viewProvider.contents
            // Most scripts of a big project name none, or only a few. Without these there is nothing to parse for.
            if ("project" !in text && "\":" !in text && "':" !in text) return EMPTY
            val dependencies = LinkedHashSet<ScriptDependency>()
            val mentions = LinkedHashSet<ProjectReference>()
            val mentionsForOthers = LinkedHashSet<ProjectReference>()
            PsiTreeUtil.processElements(file) { element ->
                val (reference, expression) = projectIn(element) ?: return@processElements true
                mentions += reference
                val blocks = blocksAround(element).toList()
                if (blocks.any { it.name in MANY_PROJECTS }) mentionsForOthers += reference
                if (expression != null) dependency(reference, expression)?.let { dependencies += it }
                true
            }
            return BuildScript(dependencies, mentions, mentionsForOthers)
        }
    }
}

/** What [file] says about other projects, read again only when it changes. */
internal fun buildScript(file: PsiFile): BuildScript = CachedValuesManager.getCachedValue(file) {
    CachedValueProvider.Result.create(BuildScript.parse(file), file)
}

/** Whether something with this name, a source set or a configuration, is there for tests. */
internal fun partNamed(name: String): Part = when {
    FIXTURES_NAME.containsMatchIn(name) -> Part.FIXTURES
    TEST_NAME.containsMatchIn(name) -> Part.TEST
    else -> Part.MAIN
}

// `testImplementation`, `androidTestApi` and `commonTest`, but not `latest`.
private val TEST_NAME = Regex("(^t|T)ests?(?![a-z])")
private val FIXTURES_NAME = Regex("(^t|T)estFixtures(?![a-z])")

/**
 * The accessor Gradle makes for a project, without the `projects.` before it: `:core:design-system` is
 * `core.designSystem`.
 */
internal fun accessorOf(path: String): String = path.trim(':').split(':').joinToString(".") { name ->
    name.split('-', '_', '.').joinToString("") { word -> word.replaceFirstChar(Char::uppercaseChar) }.replaceFirstChar(Char::lowercaseChar)
}

/** A project that [element] names, and the expression that stands for the project, if there is one. */
private fun projectIn(element: PsiElement): Pair<ProjectReference, PsiElement?>? {
    accessorIn(element)?.let { return it }
    val literal = pathLiteral(element, inSettings = false)
    if (literal == null || literal.kind != CallKind.PROJECT) {
        val text = (element as? KtStringTemplateExpression)?.plainValue() ?: (element as? GrLiteral)?.value as? String ?: return null
        return if (text.startsWith(":") && text.length > 1) ProjectReference(text.trimEnd(':'), ProjectReference.Kind.PATH) to null else null
    }
    val path = literal.absolutePath(null)
    val reference = when {
        path != null -> ProjectReference(path, ProjectReference.Kind.PATH)
        // Inside another project's block it could be a child of anything.
        literal.base(OWN) == OWN && literal.value.isNotEmpty() -> ProjectReference(literal.value.trimEnd(':'), ProjectReference.Kind.CHILD_PATH)
        else -> return null
    }
    val call = generateSequence(element.parent) { it.parent }.take(CLIMB).mapNotNull(::callOf).firstOrNull { it.name != "mapOf" } ?: return null
    return reference to call.expression.takeIf { call.name == "project" }
}

private const val OWN = "own"
private const val CLIMB = 8

/** `projects.core.network` as a whole, found at its first name. */
private fun accessorIn(element: PsiElement): Pair<ProjectReference, PsiElement>? {
    val names = ArrayList<String>()
    var whole = element
    when (element) {
        is KtNameReferenceExpression -> {
            if (element.getReferencedName() != "projects") return null
            while (true) {
                val parent = (whole.parent as? KtDotQualifiedExpression)?.takeIf { it.receiverExpression == whole } ?: break
                names += (parent.selectorExpression as? KtNameReferenceExpression)?.getReferencedName() ?: break
                whole = parent
            }
        }
        is GrReferenceExpression -> {
            if (element.referenceName != "projects" || element.qualifierExpression != null) return null
            while (true) {
                val parent = (whole.parent as? GrReferenceExpression)?.takeIf { it.qualifierExpression == whole } ?: break
                names += parent.referenceName ?: break
                whole = parent
            }
        }
        else -> return null
    }
    return if (names.isEmpty()) null else ProjectReference(names.joinToString("."), ProjectReference.Kind.ACCESSOR) to whole
}

/** [expression] stands for the project [to]. The dependency it is part of, if it is one. */
private fun dependency(to: ProjectReference, expression: PsiElement): ScriptDependency? {
    var onFixtures = false
    var argument = expression
    var call = callWith(argument) ?: return null
    while (call.name in WRAPPERS) {
        if (call.name == "testFixtures") onFixtures = true
        argument = call.expression
        call = callWith(argument) ?: return null
    }
    // implementation(…), or add("implementation", …)
    val configuration = if (call.name == "add") call.firstString else call.name
    if (configuration == null) return null

    val names = arrayListOf(configuration)
    var from: ProjectReference? = null
    var isInDependencies = false
    fun isOnDependencies(receiver: PsiElement?) = receiver?.text?.substringAfterLast('.') == "dependencies"
    for (block in sequenceOf(call) + blocksAround(call.expression)) {
        if (block !== call && !isInDependencies && block.name in NOT_DEPENDENCIES) return null
        if (block.name == "dependencies" || block === call && isOnDependencies(call.receiver)) isInDependencies = true
        if (!isInDependencies) continue
        when (block.name) {
            in MANY_PROJECTS -> return null
            // `configure(subprojects)`. With a type it is about an extension of this very project.
            "configure" -> if (!block.isTyped && block.receiver == null) return null
            // The `test` suite of `testing { suites { … } }`, whatever its name is.
            "testing" -> names += "test"
            "project" -> from = from ?: namedBy(block) ?: return null
            "rootProject" -> from = from ?: ROOT
        }
        when (val receiver = block.receiver?.let { callOf(it) ?: it }) {
            is Call -> if (receiver.name == "project") from = from ?: namedBy(receiver) ?: return null
            is PsiElement -> if (receiver.text == "rootProject") from = from ?: ROOT
        }
        if (block !== call && block.name != "project") names += listOfNotNull(block.name, block.label, block.firstString, block.receiver?.text?.takeIf { it.length < 200 })
    }
    if (!isInDependencies) return null
    val parts = names.map(::partNamed)
    val part = parts.first().takeIf { it != Part.MAIN } ?: parts.firstOrNull { it != Part.MAIN } ?: Part.MAIN
    return ScriptDependency(from, part, to, onFixtures)
}

/** The project in `project(":a") { }`. A path without the colon would depend on where that is. */
private fun namedBy(call: Call): ProjectReference? =
    call.firstString?.takeIf { it.startsWith(":") }?.let { ProjectReference(it, ProjectReference.Kind.PATH) }

private val ROOT = ProjectReference(":", ProjectReference.Kind.PATH)

/** What can be around a project inside `implementation(…)`. */
private val WRAPPERS = setOf("testFixtures", "platform", "enforcedPlatform")

/** Blocks inside `dependencies { }` that say something else, such as which version to take if someone else needs the project. */
private val NOT_DEPENDENCIES = setOf("constraints", "modules", "components")
private val MANY_PROJECTS = setOf("subprojects", "allprojects", "childProjects")

/** A call in either language. */
private class Call(
    /** With its receiver. */
    val expression: PsiElement,
    val name: String?,
    val receiver: PsiElement?,
    /** What it is assigned to, as in `val commonTest by getting { }`. */
    val label: String?,
    val firstString: String?,
    val isTyped: Boolean,
)

private fun callOf(element: PsiElement): Call? = when (element) {
    is KtQualifiedExpression -> (element.selectorExpression as? KtCallExpression)?.let(::callOf)
    is KtCallExpression -> {
        val qualified = (element.parent as? KtQualifiedExpression)?.takeIf { it.selectorExpression == element }
        val whole = qualified ?: element
        Call(
            whole,
            // `"implementation"(…)` calls the configuration with that name.
            element.calleeName() ?: (element.calleeExpression as? KtStringTemplateExpression)?.plainValue(),
            qualified?.receiverExpression,
            ((whole.parent as? KtPropertyDelegate)?.parent ?: whole.parent as? KtProperty)?.let { (it as? KtProperty)?.name },
            element.valueArguments.firstNotNullOfOrNull { (it.getArgumentExpression() as? KtStringTemplateExpression)?.plainValue() },
            element.typeArguments.isNotEmpty(),
        )
    }
    is GrMethodCall -> {
        val invoked = element.invokedExpression
        Call(
            element,
            (invoked as? GrReferenceExpression)?.referenceName ?: (invoked as? GrLiteral)?.value as? String,
            (invoked as? GrReferenceExpression)?.qualifierExpression,
            null,
            (element.expressionArguments.firstOrNull() as? GrLiteral)?.value as? String,
            false,
        )
    }
    else -> null
}

/** The call that has [expression] as an argument of its own. */
private fun callWith(expression: PsiElement): Call? = when (val parent = expression.parent) {
    is KtValueArgument -> ((parent.parent as? KtValueArgumentList)?.parent as? KtCallExpression)?.let(::callOf)
    is GrArgumentList -> (parent.parent as? GrMethodCall)?.let(::callOf)
    else -> null
}

/** The calls whose lambdas or closures are around [element], from the inside out. */
private fun blocksAround(element: PsiElement): Sequence<Call> = generateSequence(element.parent) { it.parent }
    .filter { it is KtLambdaExpression || it is GrClosableBlock }
    .mapNotNull { block -> generateSequence(block.parent) { it.parent }.take(3).firstNotNullOfOrNull(::callOf) }
