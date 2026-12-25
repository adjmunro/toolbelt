package nz.adjmunro.toolbelt.catalogs

import com.intellij.openapi.util.text.StringUtil

/** The repositories a settings script declares. */
internal class SettingsRepositories(
    val dependencies: List<Repository>,
    /** Null if the script doesn't say, and then Gradle uses the plugin portal alone. */
    val plugins: List<Repository>?,
    /** Whether repositories declared in build scripts are ignored or forbidden. */
    val overridesProjects: Boolean,
    /** Something in the script may declare repositories out of our sight. */
    val hidesSome: Boolean,
)

/**
 * Reads `repositories { }` blocks out of settings and build scripts, Kotlin or Groovy, from their text. The synced
 * model has neither the ones in settings nor any content filters, and those decide who may be asked.
 *
 * Whatever this can't read counts as a repository that can't be known, so that less gets asked and not more.
 */
internal object RepositoryScripts {
    /** Settings plugins that are known not to add repositories. */
    private val HARMLESS_PLUGINS = setOf(
        "org.gradle.toolchains.foojay-resolver", "org.gradle.toolchains.foojay-resolver-convention",
        "com.gradle.develocity", "com.gradle.enterprise", "com.gradle.common-custom-user-data-gradle-plugin",
        "com.android.settings",
    )

    private val OVERRIDING_MODES = setOf(listOf("FAIL_ON_PROJECT_REPOS"), listOf("PREFER_SETTINGS"))

    fun settings(script: String): SettingsRepositories {
        val tokens = tokens(script)
        val dependencies = mutableListOf<Repository>()
        var plugins: MutableList<Repository>? = null
        var overridesProjects = false
        var unknownPlugin = false
        // Blocks we understand. Any other mention of repositories hides something.
        var understood = 0

        fun management(statement: Statement, dependencySide: Boolean) {
            for (child in statement.block) when (child.path) {
                listOf("repositories") -> if (child.isPlainBlock) {
                    understood++
                    val found = repositories(child.block)
                    if (dependencySide) dependencies += found
                    else plugins = (plugins ?: mutableListOf()).apply { addAll(found) }
                }
                listOf("repositoriesMode"), listOf("repositoriesMode", "set") ->
                    if (dependencySide) overridesProjects = child.words - "RepositoriesMode" in OVERRIDING_MODES
            }
        }
        for (statement in Parser(tokens).statements()) {
            val path = statement.path.dropWhile { it == "settings" || it == "this" }
            when (path.firstOrNull()) {
                "dependencyResolutionManagement" -> management(statement.under(path), dependencySide = true)
                "pluginManagement" -> management(statement.under(path), dependencySide = false)
                // The settings script's own class path.
                "buildscript" -> understood += statement.block.count { it.path == listOf("repositories") }
                "plugins" -> if (statement.block.any { it.path != listOf("id") || it.strings.firstOrNull() !in HARMLESS_PLUGINS }) unknownPlugin = true
            }
        }
        val mentioned = tokens.count { it is Token.Word && it.text == "repositories" }
        return SettingsRepositories(dependencies, plugins, overridesProjects, unknownPlugin || mentioned > understood || appliesSomething(tokens))
    }

    /** What a root build script declares for all projects, or null if some of it can't be read. */
    fun rootBuild(script: String): List<Repository>? {
        val tokens = tokens(script)
        val found = mutableListOf<Repository>()
        var understood = 0
        fun visit(statements: List<Statement>) {
            for (statement in statements) when (statement.path) {
                listOf("repositories") -> if (statement.isPlainBlock) {
                    understood++
                    found += repositories(statement.block)
                }
                listOf("allprojects"), listOf("subprojects") -> visit(statement.block)
                listOf("buildscript") -> understood += statement.block.count { it.path == listOf("repositories") }
            }
        }
        visit(Parser(tokens).statements())
        return found.takeIf { tokens.count { it is Token.Word && it.text == "repositories" } == understood }
    }

    /** Whether an init script could add repositories to every build on this machine. */
    fun mayDeclareRepositories(initScript: String): Boolean =
        tokens(initScript).let { tokens -> tokens.any { it is Token.Word && it.text == "repositories" } || appliesSomething(tokens) }

    /** `apply(from = ...)` or `apply plugin: ...`, but not the `apply false` of a plugin that isn't applied here. */
    private fun appliesSomething(tokens: List<Token>): Boolean = tokens.indices.any { i ->
        (tokens[i] as? Token.Word)?.text == "apply" &&
            (tokens.drop(i + 1).take(2).firstOrNull { it !is Token.Symbol } as? Token.Word)?.text != "false"
    }

    /** `dependencyResolutionManagement.repositories { }` as if it were written with two blocks. */
    private fun Statement.under(path: List<String>): Statement =
        if (path.size == 1) this else Statement(path.take(1), emptyList(), emptyList(), false, listOf(Statement(path.drop(1), strings, words, isComputed, block)))

    private fun repositories(statements: List<Statement>): List<Repository> {
        // These change or remove repositories declared earlier in the block, so nothing in it can be relied on.
        if (statements.any { it.path.last() in REWRITES }) return listOf(Repository.UNKNOWN)
        return statements.flatMap(::repositories)
    }

    private val REWRITES = setOf(
        "all", "configureEach", "withType", "named", "matching", "clear", "removeIf", "removeAll", "remove", "retainAll",
        "addFirst", "whenObjectAdded", "getByName", "getAt", "each", "forEach",
    )

    private fun repositories(statement: Statement): List<Repository> = when (statement.path.singleOrNull()) {
        "google" -> listOf(known(PublicRepositories.google, statement))
        "mavenCentral" -> listOf(known(PublicRepositories.central, statement))
        "gradlePluginPortal" -> listOf(known(PublicRepositories.pluginPortal, statement))
        "mavenLocal" -> listOf(LocalMaven.folder?.let { Repository(null, filter(statement.block), folder = it) } ?: Repository.UNKNOWN)
        "maven" -> maven(statement)
        "ivy", "flatDir" -> listOf(Repository(null, filter(statement.block)))
        "exclusiveContent" -> {
            val filter = filter(statement.block)
            statement.block.filter { it.path == listOf("forRepository") || it.path == listOf("forRepositories") }
                .flatMap { it.block.flatMap(::repositories) }
                // The repository may be a variable from elsewhere. The claim still holds without its address.
                .ifEmpty { listOf(Repository.UNKNOWN) }
                .map { Repository(it.url, filter, exclusive = true, folder = it.folder) }
        }
        // A condition, a helper function, or anything else that may declare one. If it may claim groups for itself,
        // not even the repositories before it can be asked.
        else -> listOf(if (statement.mentions("exclusiveContent")) Repository(null, ContentFilter(isUnclear = true), exclusive = true) else Repository.UNKNOWN)
    }

    private fun Statement.mentions(name: String): Boolean = name in path || name in words || block.any { it.mentions(name) }

    /** `google { url = ... }` is allowed, and is some other repository. */
    private fun known(url: String, statement: Statement): Repository =
        if (statement.block.any { it.isAddress() || it.path.last() in CONTROL_FLOW }) Repository.UNKNOWN else Repository(url, filter(statement.block))

    private fun maven(statement: Statement): List<Repository> {
        // Lookups never concern snapshots.
        if (statement.block.any { it.path == listOf("mavenContent") && it.block.any { rule -> rule.path == listOf("snapshotsOnly") } }) return emptyList()
        val addresses = statement.block.filter { it.isAddress() } + listOfNotNull(statement.takeIf { it.strings.isNotEmpty() })
        val isClear = statement.block.none { it.path.last() in CONTROL_FLOW }
        val url = addresses.singleOrNull()?.takeIf { isClear }?.let(::address)?.let(RepositoryAddress::clean)
        return listOf(Repository(url, filter(statement.block)))
    }

    private fun Statement.isAddress() = path.last() == "url" || path.last() == "setUrl" || path.last() == "artifactUrls"

    private val CONTROL_FLOW = setOf("if", "else", "when", "switch", "try", "for", "while", "with", "run", "let", "also")

    /** The address, if it is one plain string with nothing done to it. */
    private fun address(statement: Statement): String? =
        statement.strings.singleOrNull()?.takeIf { !statement.isComputed && statement.words.all { word -> word in ADDRESS_WORDS } }

    private val ADDRESS_WORDS = setOf("url", "uri", "URI", "URL", "java", "net", "create", "toURI", "new")

    private fun filter(block: List<Statement>): ContentFilter {
        val includes = mutableListOf<(Coordinate) -> Boolean>()
        val excludes = mutableListOf<(Coordinate) -> Boolean>()
        var isUnclear = false
        for (rule in block.filter { it.path.last() in setOf("content", "mavenContent", "filter") }.flatMap { it.block }) {
            val name = rule.path.singleOrNull().orEmpty()
            if (name == "releasesOnly") continue
            val matcher = matcher(rule, name)
            when {
                matcher == null -> isUnclear = true
                name.startsWith("include") -> includes += matcher
                else -> excludes += matcher
            }
        }
        return ContentFilter(includes, excludes, isUnclear)
    }

    private fun matcher(rule: Statement, name: String): ((Coordinate) -> Boolean)? {
        if (rule.isComputed || rule.words.isNotEmpty() || rule.block.isNotEmpty() || null in rule.strings) return null
        val first = rule.strings.getOrNull(0) ?: return null
        val second = rule.strings.getOrNull(1)
        return when (name) {
            "includeGroup", "excludeGroup" -> ({ it.group == first })
            "includeGroupAndSubgroups", "excludeGroupAndSubgroups" -> ({ it.group == first || it.group.startsWith("$first.") })
            "includeGroupByRegex", "excludeGroupByRegex" -> regex(first)?.let { regex -> { regex.matches(it.group) } }
            // Leaving out single versions says nothing about the rest, so excludeVersion stays unclear.
            "includeModule", "excludeModule", "includeVersion" -> second?.let { { c -> c.group == first && c.name == second } }
            "includeModuleByRegex", "excludeModuleByRegex", "includeVersionByRegex" -> {
                val group = regex(first)
                val module = second?.let(::regex)
                if (group == null || module == null) null else ({ group.matches(it.group) && module.matches(it.name) })
            }
            else -> null
        }
    }

    private fun regex(text: String): Regex? = runCatching { Regex(text) }.getOrNull()

    /** A call or assignment: `url = uri("x")`, `maven("x") { }`, `repositoriesMode.set(X)`. */
    private class Statement(
        /** The dotted name it starts with. */
        val path: List<String>,
        /** The string literals it is given. Null for one that is put together at run time. */
        val strings: List<String?>,
        /** Any other names in it. */
        val words: List<String>,
        /** Has an operator in it, so the value is more than the string. */
        val isComputed: Boolean,
        val block: List<Statement>,
    ) {
        /** `repositories { }` with no argument that may bring in more. */
        val isPlainBlock: Boolean get() = strings.isEmpty() && words.isEmpty() && !isComputed
    }

    private sealed interface Token {
        class Word(val text: String) : Token
        /** Null text if the string is put together at run time. */
        class Text(val text: String?) : Token
        class Symbol(val char: Char) : Token
    }

    private class Parser(private val tokens: List<Token>) {
        private var position = 0

        fun statements(): List<Statement> {
            val result = mutableListOf<Statement>()
            while (position < tokens.size) {
                val token = tokens[position]
                if (token is Token.Word) {
                    result += statement()
                    continue
                }
                position++
                if (token is Token.Symbol && token.char == '}') return result
                // A block with no name of its own.
                if (token is Token.Symbol && token.char == '{') result += statements()
            }
            return result
        }

        private fun statement(): Statement {
            val path = mutableListOf<String>()
            val strings = mutableListOf<String?>()
            val words = mutableListOf<String>()
            var isPathOpen = true
            var isComputed = false
            var depth = 0
            fun result(block: List<Statement> = emptyList()) = Statement(path, strings, words, isComputed, block)
            while (position < tokens.size) {
                when (val token = tokens[position]) {
                    is Token.Word ->
                        if (isPathOpen && depth == 0 && (path.isEmpty() || isAfterDot())) path += token.text
                        else {
                            words += token.text
                            if (depth == 0) isPathOpen = false
                        }
                    is Token.Text -> {
                        strings += token.text
                        if (depth == 0) isPathOpen = false
                    }
                    is Token.Symbol -> when (token.char) {
                        '(' -> depth++
                        ')' -> if (depth > 0) depth-- else return result()
                        '{' -> {
                            position++
                            val block = statements()
                            if (depth == 0) return result(block)
                            // A lambda among the arguments.
                            isComputed = true
                            continue
                        }
                        '}' -> return result()
                        '\n', ';' -> if (depth == 0) {
                            position++
                            return result()
                        }
                        '=' -> if (depth == 0) isPathOpen = false
                        '.', ',', ':' -> Unit
                        else -> isComputed = true
                    }
                }
                position++
            }
            return result()
        }

        private fun isAfterDot() = (tokens.getOrNull(position - 1) as? Token.Symbol)?.char == '.'
    }

    private fun tokens(script: String): List<Token> {
        val result = mutableListOf<Token>()
        var i = 0
        while (i < script.length) {
            val char = script[i]
            when {
                script.startsWith("//", i) -> i = script.indexOf('\n', i).orEnd(script)
                script.startsWith("/*", i) -> i = script.indexOf("*/", i + 2).let { if (it < 0) script.length else it + 2 }
                script.startsWith("\"\"\"", i) || script.startsWith("'''", i) -> {
                    val quote = script.substring(i, i + 3)
                    val end = script.indexOf(quote, i + 3).orEnd(script)
                    val text = script.substring(i + 3, end)
                    result += Token.Text(text.takeUnless { char == '"' && '$' in it })
                    i = end + 3
                }
                char == '"' || char == '\'' -> {
                    var end = i + 1
                    while (end < script.length && script[end] != char && script[end] != '\n') end += if (script[end] == '\\') 2 else 1
                    end = minOf(end, script.length)
                    val raw = script.substring(i + 1, end)
                    val dynamic = char == '"' && Regex("(?<!\\\\)\\$").containsMatchIn(raw)
                    result += Token.Text(if (dynamic) null else StringUtil.unescapeStringCharacters(raw.replace("\\$", "$")))
                    i = end + 1
                }
                char.isJavaIdentifierStart() -> {
                    val end = (i until script.length).firstOrNull { !script[it].isJavaIdentifierPart() } ?: script.length
                    result += Token.Word(script.substring(i, end))
                    i = end
                }
                else -> {
                    if (!char.isWhitespace() || char == '\n') result += Token.Symbol(char)
                    i++
                }
            }
        }
        return result
    }

    private fun Int.orEnd(script: String) = if (this < 0) script.length else this
}
