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
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPropertyDelegate
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.KtValueArgumentList
import org.jetbrains.plugins.groovy.lang.psi.api.statements.arguments.GrArgumentList
import org.jetbrains.plugins.groovy.lang.psi.api.statements.blocks.GrClosableBlock
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.GrMethodCall
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.GrParenthesizedExpression
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.GrReferenceExpression
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.literals.GrLiteral
import java.beans.Introspector

/** What of a module something belongs to. Tests can go in circles, and what tests share is passed on only to other tests. */
internal enum class Part { MAIN, FIXTURES, TEST }

/** How a build script names a project. */
internal data class ProjectReference(val text: String, private val kind: Kind) {
    enum class Kind { PATH, CHILD_PATH, KOTLIN_ACCESSOR, GROOVY_ACCESSOR }

    /** The full path, if it can be told. */
    fun path(ownPath: String, accessors: ProjectAccessors): String? = when (kind) {
        Kind.PATH -> text
        Kind.CHILD_PATH -> childPath(ownPath, text)
        Kind.KOTLIN_ACCESSOR -> accessors.kotlin[text]
        Kind.GROOVY_ACCESSOR -> accessors.groovy[text]
    }
}

internal data class ScriptDependency(
    /** The project whose dependency it is, if that isn't the script's own. */
    val from: ProjectReference?,
    val part: Part,
    /** What could be the name of its source set, as only the sync knows what a source set with a name of its own is for. */
    val sourceSets: Set<String>,
    val to: ProjectReference,
    /** Whether it asks for the test fixtures of [to]. */
    val onFixtures: Boolean,
    /** Whether whoever uses the module can use [to] too, as with `api`. */
    val isPassedOn: Boolean,
)

/** A project that a script names for a reason we can't read, such as a loop. */
internal data class Mention(
    val project: ProjectReference,
    /** What it is for, or null if it could be anything. */
    val part: Part?,
)

/**
 * What a build script says about other projects, without running it. Only a plain `implementation(project(":a"))` and the
 * like count as a dependency. What a loop or a function adds is left to the sync.
 */
internal data class BuildScript(
    val dependencies: Set<ScriptDependency>,
    /** Every other place where it names a project that could lead to a dependency. */
    val mentions: Set<Mention>,
    /** Those inside `subprojects { }` and the like. */
    val mentionsForOthers: Set<Mention>,
) {
    companion object {
        val EMPTY = BuildScript(emptySet(), emptySet(), emptySet())

        fun parse(file: PsiFile): BuildScript {
            val text = file.viewProvider.contents
            // Most scripts of a big project name none, or only a few. Without these there is nothing to parse for.
            if ("project" !in text && "\":" !in text && "':" !in text) return EMPTY
            val dependencies = LinkedHashSet<ScriptDependency>()
            val mentions = LinkedHashSet<Mention>()
            val mentionsForOthers = LinkedHashSet<Mention>()
            PsiTreeUtil.processElements(file) { element ->
                val (reference, expression) = projectIn(element) ?: return@processElements true
                val dependency = expression?.let { dependency(reference, it) }
                when {
                    blocksAround(element).any(::isForMany) -> mentionsForOthers += Mention(reference, dependency?.part)
                    dependency != null -> dependencies += dependency
                    else -> mentions += Mention(reference, null)
                }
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

/** The paths of a build's projects by what a script calls them after `projects.`, such as `core.designSystem`. */
internal class ProjectAccessors(rootName: String, paths: Collection<String>) {
    val kotlin: Map<String, String> = accessors(rootName, paths, ::kotlinProperty)
    val groovy: Map<String, String> = accessors(rootName, paths, Introspector::decapitalize)

    /** Every project can also be reached through the root project, but a module that is called the same comes first. */
    private fun accessors(rootName: String, paths: Collection<String>, property: (String) -> String): Map<String, String> {
        fun nameOf(path: String) = path.trim(':').split(':').joinToString(".") { property(capitalised(it)) }
        val root = nameOf(rootName.replace(':', '-'))
        val modules = paths.filter { it != ":" }.associateBy(::nameOf)
        return mapOf(root to ":") + modules.mapKeys { "$root.${it.key}" } + modules
    }

    /** Gradle makes `getDesignSystem()` for `design-system`. */
    private fun capitalised(name: String) = name.split('-', '_', '.').joinToString("") { it.replaceFirstChar(Char::uppercaseChar) }

    /** Kotlin lowers all the capitals at the start, but not the last one if there is more to come: `getIOSApp()` is `iosApp`. */
    private fun kotlinProperty(name: String): String {
        val capitals = name.indexOfFirst { !it.isUpperCase() }.let { if (it < 0) name.length else it }
        val lowered = if (capitals in 2 until name.length) capitals - 1 else maxOf(capitals, 1)
        return name.take(lowered).lowercase() + name.drop(lowered)
    }
}

/** A project that [element] names, and the expression that stands for the project, if there is one. */
private fun projectIn(element: PsiElement): Pair<ProjectReference, PsiElement?>? {
    accessorIn(element)?.let { return it }
    val literal = pathLiteral(element, inSettings = false)
    if (literal == null || literal.kind != CallKind.PROJECT) {
        val text = (element as? KtStringTemplateExpression)?.plainValue() ?: (element as? GrLiteral)?.value as? String ?: return null
        return if (text.startsWith(":") && text.length > 1) ProjectReference(text.trimEnd(':'), ProjectReference.Kind.PATH) to null else null
    }
    // This only says which project to configure first.
    val named = generateSequence(element.parent) { it.parent }.take(CLIMB).mapNotNull(::callOf).firstOrNull { it.name != "mapOf" } ?: return null
    if (named.name == "evaluationDependsOn") return null
    val path = literal.absolutePath(null)
    val reference = when {
        path != null -> ProjectReference(path, ProjectReference.Kind.PATH)
        // Inside another project's block it could be a child of anything.
        literal.base(OWN) == OWN && literal.value.isNotEmpty() -> ProjectReference(literal.value.trimEnd(':'), ProjectReference.Kind.CHILD_PATH)
        else -> return null
    }
    return reference to named.expression.takeIf { named.name == "project" }
}

private const val OWN = "own"
private const val CLIMB = 8

/** `projects.core.network` as a whole, found at its first name. */
private fun accessorIn(element: PsiElement): Pair<ProjectReference, PsiElement>? {
    val names = ArrayList<String>()
    var whole = element
    val kind = if (element is GrReferenceExpression) ProjectReference.Kind.GROOVY_ACCESSOR else ProjectReference.Kind.KOTLIN_ACCESSOR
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
    return if (names.isEmpty()) null else ProjectReference(names.joinToString("."), kind) to whole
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
    val configuration = (if (call.name == "add") call.firstString else call.name) ?: return null

    val names = arrayListOf(configuration)
    var from: ProjectReference? = null
    var isInDependencies = false
    fun isOnDependencies(receiver: PsiElement?) = receiver?.text?.substringAfterLast('.') == "dependencies"
    for (block in sequenceOf(call) + blocksAround(call.expression)) {
        if (block !== call && !isInDependencies && block.name in NOT_DEPENDENCIES) return null
        if (block.name == "dependencies" || block === call && isOnDependencies(call.receiver)) isInDependencies = true
        if (!isInDependencies) continue
        when (block.name) {
            // The `test` suite of `testing { suites { … } }`, whatever its name is.
            "testing" -> names += "test"
            "project" -> from = from ?: namedBy(block) ?: return null
            "rootProject" -> from = from ?: ROOT
        }
        when (val receiver = block.receiver?.let { callOf(it) ?: it }) {
            is Call -> if (receiver.name == "project") from = from ?: namedBy(receiver) ?: return null
            is PsiElement -> if (receiver.text == "rootProject") from = from ?: ROOT
        }
        if (block === call || block.name == "project") continue
        names += listOfNotNull(block.name, block.label, block.firstString.takeIf { block.name in BY_NAME })
        // `commonTest.dependencies { }` and `named("commonTest").configure { }`
        for (receiver in generateSequence(block.receiver) { callOf(it)?.receiver }) {
            names += callOf(receiver)?.let { listOfNotNull(it.name, it.firstString.takeIf { _ -> it.name in BY_NAME }) }
                ?: receiver.text.split('.').map { it.trim() }
        }
    }
    if (!isInDependencies) return null
    val parts = names.map(::partNamed)
    val part = parts.first().takeIf { it != Part.MAIN } ?: parts.firstOrNull { it != Part.MAIN } ?: Part.MAIN
    val sourceSets = (names.drop(1) + CONFIGURATION_KINDS.filter { configuration.endsWith(it) }.map(configuration::removeSuffix)).filterTo(HashSet()) { it.isNotEmpty() }
    return ScriptDependency(from, part, sourceSets, to, onFixtures, isPassedOn = NOT_PASSED_ON.none { configuration.endsWith(it, ignoreCase = true) })
}

/** What comes after the name of the source set in that of a configuration. */
private val CONFIGURATION_KINDS = listOf("Implementation", "Api", "CompileOnly", "CompileOnlyApi", "RuntimeOnly")

/** Of any other configuration we don't know what it does. */
private val NOT_PASSED_ON = listOf("implementation", "runtimeOnly", "compileOnly")

/** Calls whose first argument is the name of a source set. */
private val BY_NAME = setOf("named", "getByName", "create", "register", "maybeCreate")

/** Whether [block] is about several projects, so that we can't tell which: `configure(subprojects) { }`, `subprojects.each { }`. */
private fun isForMany(block: Call): Boolean = block.name in MANY_PROJECTS || block.receiver?.text?.let(MANY_NAMED::containsMatchIn) == true ||
    // With a type it is about an extension of this very project.
    block.name == "configure" && !block.isTyped && block.receiver == null

/** The project in `project(":a") { }`. A path without the colon would depend on where that is. */
private fun namedBy(call: Call): ProjectReference? =
    call.firstString?.takeIf { it.startsWith(":") }?.let { ProjectReference(it, ProjectReference.Kind.PATH) }

private val ROOT = ProjectReference(":", ProjectReference.Kind.PATH)

/** What can be around a project inside `implementation(…)`. */
private val WRAPPERS = setOf("testFixtures", "platform", "enforcedPlatform")

/** Blocks inside `dependencies { }` that say something else, such as which version to take if someone else needs the project. */
private val NOT_DEPENDENCIES = setOf("constraints", "modules", "components")
private val MANY_PROJECTS = setOf("subprojects", "allprojects", "childProjects")
private val MANY_NAMED = Regex(MANY_PROJECTS.joinToString("|", "\\b(", ")\\b"))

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

/** The call that has [expression] as an argument of its own. Brackets around it change nothing, and neither does `.also { }`. */
private fun callWith(expression: PsiElement): Call? = when (val parent = expression.parent) {
    is KtParenthesizedExpression, is GrParenthesizedExpression -> callWith(parent)
    is KtQualifiedExpression -> if (parent.receiverExpression == expression && callOf(parent)?.name in SAME_AGAIN) callWith(parent) else null
    is KtValueArgument -> ((parent.parent as? KtValueArgumentList)?.parent as? KtCallExpression)?.let(::callOf)
    is GrArgumentList -> (parent.parent as? GrMethodCall)?.let(::callOf)
    else -> null
}

private val SAME_AGAIN = setOf("also", "apply")

/** The calls whose lambdas or closures are around [element], from the inside out. */
private fun blocksAround(element: PsiElement): Sequence<Call> = generateSequence(element.parent) { it.parent }
    .filter { it is KtLambdaExpression || it is GrClosableBlock }
    .mapNotNull { block -> generateSequence(block.parent) { it.parent }.take(3).firstNotNullOfOrNull(::callOf) }
