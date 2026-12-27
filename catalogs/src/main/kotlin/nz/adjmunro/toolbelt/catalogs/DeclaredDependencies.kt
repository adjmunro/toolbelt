package nz.adjmunro.toolbelt.catalogs

import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.util.PsiTreeUtil
import nz.adjmunro.toolbelt.gradlemodel.GradleBuild
import nz.adjmunro.toolbelt.gradlemodel.script.Call
import nz.adjmunro.toolbelt.gradlemodel.script.CallKind
import nz.adjmunro.toolbelt.gradlemodel.script.ProjectAccessors
import nz.adjmunro.toolbelt.gradlemodel.script.blocksAround
import nz.adjmunro.toolbelt.gradlemodel.script.callOf
import nz.adjmunro.toolbelt.gradlemodel.script.pathLiteral
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtLambdaArgument
import org.jetbrains.kotlin.psi.KtLiteralStringTemplateEntry
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import org.jetbrains.plugins.groovy.lang.psi.api.statements.blocks.GrClosableBlock
import org.jetbrains.plugins.groovy.lang.psi.api.statements.blocks.GrCodeBlock
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.GrMethodCall
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.GrReferenceExpression
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.literals.GrLiteral

/** A `dependencies { }` block of the module itself. */
internal class DependenciesBlock(
    /** The word `dependencies`. */
    val name: PsiElement,
    /** The brackets and what is between them. */
    val body: PsiElement,
    /** The source set it is for, as in `commonMain.dependencies { }`. Empty for one at the top of the script. */
    val sourceSet: String,
) {
    /** What Gradle calls [configuration] outside the block: `implementation` for `commonMain` is `commonMainImplementation`. */
    fun fullName(configuration: String): String =
        if (sourceSet.isEmpty()) configuration else sourceSet + configuration.replaceFirstChar(Char::uppercaseChar)

    /** What the block itself calls a configuration, or null if it has none by that name. */
    fun nameInside(configuration: String): String? = when {
        sourceSet.isEmpty() -> configuration
        configuration.startsWith(sourceSet) ->
            // The rest of `testFixturesApi` isn't one of `test`.
            configuration.removePrefix(sourceSet).replaceFirstChar(Char::lowercaseChar).takeIf { it in KINDS }
        else -> null
    }

    private companion object {
        val KINDS = setOf("implementation", "api", "compileOnly", "compileOnlyApi", "runtimeOnly")
    }
}

/** One line of a `dependencies` block, such as `implementation(libs.okio)`. */
internal class DeclaredDependency(
    val block: DependenciesBlock,
    /** All of it. */
    val statement: PsiElement,
    /** The name of the configuration, or the string with it, as in `add("implementation", …)`. */
    val configurationElement: PsiElement,
    /** As the block has it. */
    val configuration: String,
    /** What it depends on. */
    val argument: PsiElement,
) {
    val hasQuotedConfiguration: Boolean get() = configurationElement is KtStringTemplateExpression || configurationElement is GrLiteral

    /** Whether it stands in the block itself, rather than inside an `if` in there. */
    val isDirectlyInBlock: Boolean get() = statement.parent.let { it == block.body || it.parent == block.body }

    /** Whether it asks for a certain part of a library. A report has that as another dependency, under the same name. */
    val asksForCapability: Boolean by lazy(LazyThreadSafetyMode.NONE) {
        PsiTreeUtil.findChildrenOfAnyType(statement, KtCallExpression::class.java, GrMethodCall::class.java)
            .any { callOf(it)?.name in CAPABILITY_CALLS }
    }
}

private val CAPABILITY_CALLS = setOf("requireCapability", "requireCapabilities", "requireFeature")

/** The dependencies in a script that stand on a line of their own, found by the shape of the code alone. */
internal class DeclaredDependencies private constructor(val blocks: List<DependenciesBlock>, val all: List<DeclaredDependency>) {
    fun of(block: DependenciesBlock): List<DeclaredDependency> = all.filter { it.block == block }

    companion object {
        fun parse(file: PsiFile): DeclaredDependencies {
            val blocks = LinkedHashMap<PsiElement, DependenciesBlock?>()
            val all = ArrayList<DeclaredDependency>()
            PsiTreeUtil.processElements(file) { element ->
                val call = if (element is KtCallExpression || element is GrMethodCall) callOf(element) else null
                if (call != null) {
                    if (call.name == "dependencies") blocks[call.expression] = block(element, call)
                    // Blocks come before what is in them.
                    else if (isStatement(call.expression)) blocksAround(call.expression).firstOrNull()?.let { blocks[it.expression] }
                        ?.let { dependency(it, element, call) }?.let(all::add)
                }
                true
            }
            return DeclaredDependencies(blocks.values.filterNotNull(), all)
        }

        /** Not `if (a) implementation(b)`, which would lose its body along with the line. */
        private fun isStatement(expression: PsiElement) = expression.parent.let { it is KtBlockExpression || it is GrCodeBlock }

        private fun block(element: PsiElement, call: Call): DependenciesBlock? {
            val body = when (element) {
                is KtCallExpression -> element.lambdaArguments.singleOrNull()?.getLambdaExpression()?.functionLiteral
                is GrMethodCall -> element.closureArguments.singleOrNull()
                else -> null
            } ?: return null
            val name = when (element) {
                is KtCallExpression -> element.calleeExpression
                is GrMethodCall -> (element.invokedExpression as? GrReferenceExpression)?.referenceNameElement
                else -> null
            } ?: return null
            return DependenciesBlock(name, body, sourceSetOf(call) ?: return null)
        }

        /** Null if the block isn't about this module's own code, as in `buildscript { }` and `subprojects { }`. */
        private fun sourceSetOf(call: Call): String? {
            val blocks = blocksAround(call.expression).toList()
            // project(":a").afterEvaluate { dependencies { } } is about the other project.
            if (blocks.any { !isOwn(it.receiver) }) return null
            val around = blocks.filter { it.name !in TRANSPARENT }
            val names = around.map { it.name }
            val receiver = call.receiver
            if (receiver != null && receiver.text != "this") {
                if (names.any { it !in SOURCE_SET_PARENTS }) return null
                if (receiver.text == "project") return ""
                // commonMain.dependencies { }, sourceSets.commonMain.dependencies { }, sourceSets.named("commonMain").dependencies { }
                val named = callOf(receiver)
                val path = if (named != null) named.receiver?.let(::segments).orEmpty() else segments(receiver).dropLast(1)
                if (path.any { it !in OWN_PATH } || (names + path).none { it in SOURCE_SET_LISTS }) return null
                return if (named != null) nameOf(named) else segments(receiver).last()
            }
            return when {
                names.isEmpty() -> ""
                // Since Kotlin 2.2 the common code has a short form.
                names == listOf("kotlin") -> "commonMain"
                names.drop(1).any { it in SOURCE_SET_LISTS } && names.drop(1).all { it in SOURCE_SET_PARENTS } -> nameOf(around.first())
                else -> null
            }
        }

        /** Whether a block with this in front of it is still about the module of the script. */
        private fun isOwn(receiver: PsiElement?): Boolean = receiver == null || segments(receiver).all { it in OWN_PATH }

        /** `kotlin` and `sourceSets` for `kotlin.sourceSets`. A call stays as it is written, so it is none of the names we know. */
        private fun segments(expression: PsiElement): List<String> = expression.text.split('.').map { it.trim() }

        /** `commonMain` for `val commonMain by getting { }`, `getByName("commonMain") { }` and `commonMain { }`. */
        private fun nameOf(call: Call): String? = call.label ?: if (call.name in BY_NAME) call.firstString else call.name

        private val TRANSPARENT = setOf("afterEvaluate", "withPlugin", "withId")
        private val SOURCE_SET_LISTS = setOf("sourceSets", "suites")
        private val SOURCE_SET_PARENTS = SOURCE_SET_LISTS + setOf("kotlin", "testing")

        /** What can lead to a part of the module itself. */
        private val OWN_PATH = SOURCE_SET_PARENTS + setOf("project", "this", "plugins", "pluginManager")
        private val BY_NAME = setOf("named", "getByName", "create", "register", "maybeCreate")

        private fun dependency(block: DependenciesBlock, element: PsiElement, call: Call): DeclaredDependency? {
            // dependencies.implementation(…) and the like are about something else.
            if (call.receiver != null) return null
            val arguments = argumentsOf(element) ?: return null
            if (call.name == "add") {
                val name = arguments.getOrNull(0) ?: return null
                return DeclaredDependency(block, call.expression, name, call.firstString ?: return null, arguments.getOrNull(1) ?: return null)
            }
            val name = when (element) {
                is KtCallExpression -> element.calleeExpression
                is GrMethodCall -> element.invokedExpression.let { (it as? GrReferenceExpression)?.referenceNameElement ?: it }
                else -> null
            } ?: return null
            return DeclaredDependency(block, call.expression, name, call.name ?: return null, arguments.singleOrNull() ?: return null)
        }

        /** Null if they have names, as in `group: "a", name: "b"`. */
        private fun argumentsOf(call: PsiElement): List<PsiElement>? = when (call) {
            is KtCallExpression -> call.valueArguments.filter { it !is KtLambdaArgument }
                .map { it.takeIf { !it.isNamed() }?.getArgumentExpression() ?: return null }
            is GrMethodCall -> if (call.namedArguments.isEmpty()) call.expressionArguments.filter { it !is GrClosableBlock } else null
            else -> null
        }

        /** The arguments of a call that has nothing special about it. */
        fun plainArgumentsOf(call: Call): List<PsiElement>? =
            argumentsOf((call.expression as? KtDotQualifiedExpression)?.selectorExpression ?: call.expression)
    }
}

/** What the argument of a dependency stands for, in terms of a report. */
internal class DependencyNames(private val script: PsiFile, private val ownPath: String, private val build: GradleBuild) {
    private val accessors by lazy(LazyThreadSafetyMode.NONE) { ProjectAccessors(build.name, build.modules.map { it.path }) }
    private val catalogs = HashMap<String, Catalog?>()

    /** What comes after `projects.` for the project at [path]. */
    fun accessorOf(path: String, isKotlin: Boolean): String? =
        (if (isKotlin) accessors.kotlin else accessors.groovy).filterValues { it == path }.keys.minByOrNull { it.length }

    /** One project or library, or everything in a bundle. Empty if it can't be told, or if it is a platform. */
    fun idsOf(argument: PsiElement): List<DependencyId> {
        stringId(argument)?.let { return listOf(it) }
        val names = namesIn(argument)
        if (names != null) return if (names.first() == "projects") listOfNotNull(accessorId(argument, names.drop(1))) else catalogIds(names)
        val call = callOf(argument) ?: return emptyList()
        return when (call.name) {
            "project" -> listOfNotNull(projectId(call))
            "kotlin" -> listOfNotNull(call.firstString?.takeIf { call.receiver == null }?.let { DependencyId("org.jetbrains.kotlin:kotlin-$it") })
            "testFixtures" -> DeclaredDependencies.plainArgumentsOf(call)?.singleOrNull()?.let(::idsOf).orEmpty().map { it.copy(onFixtures = true) }
            "get", "asProvider" -> call.receiver?.let(::namesIn)?.let(::catalogIds).orEmpty()
            else -> emptyList()
        }
    }

    /** `project(":a")`, but not one that asks for a certain configuration. */
    private fun projectId(call: Call): DependencyId? {
        val argument = DeclaredDependencies.plainArgumentsOf(call)?.singleOrNull() ?: return null
        val literal = pathLiteral(argument, inSettings = false)?.takeIf { it.kind == CallKind.PROJECT } ?: return null
        return literal.absolutePath(ownPath)?.let { DependencyId(it) }
    }

    private fun accessorId(argument: PsiElement, names: List<String>): DependencyId? {
        val paths = if (argument is GrReferenceExpression) accessors.groovy else accessors.kotlin
        return paths[names.joinToString(".")]?.let { DependencyId(it) }
    }

    private fun catalogIds(names: List<String>): List<DependencyId> {
        val catalog = catalogs.getOrPut(names.first()) { CatalogFiles.find(script, names.first())?.let(Catalog::of) } ?: return emptyList()
        return when (val entry = catalog.find(names.drop(1))) {
            is LibraryEntry -> listOf(entry)
            is BundleEntry -> entry.members.mapNotNull(catalog::library)
            else -> emptyList()
        }.map { DependencyId(it.coordinate.toString()) }
    }

    /** `libs` and `okio` for `libs.okio`. */
    private fun namesIn(expression: PsiElement): List<String>? = when (expression) {
        is KtDotQualifiedExpression -> plainNames(expression)
        is GrReferenceExpression -> plainNames(expression)
        else -> null
    }?.takeIf { it.size > 1 }

    /** `"group:name:version"`, also if the version is a variable. */
    private fun stringId(expression: PsiElement): DependencyId? {
        val parts = startOf(expression)?.split(':') ?: return null
        // Without a version, the name has to be all there.
        if (parts.size < 2 || parts[0].isBlank() || parts[1].isBlank()) return null
        return DependencyId("${parts[0]}:${parts[1].substringBefore('@')}")
    }

    /** The text of a string up to the first variable, or null if the name of a library could go on after that. */
    private fun startOf(expression: PsiElement): String? {
        val content = when (expression) {
            is KtStringTemplateExpression ->
                expression.entries.takeWhile { it is KtLiteralStringTemplateEntry }.joinToString("") { it.text } to
                    expression.entries.all { it is KtLiteralStringTemplateEntry }
            is GrLiteral -> (expression.value as? String)?.let { it to true }
                ?: (expression.text.trim('"').substringBefore('$') to false)
            else -> return null
        }
        return content.first.takeIf { content.second || it.count { char -> char == ':' } >= 2 }
    }
}
