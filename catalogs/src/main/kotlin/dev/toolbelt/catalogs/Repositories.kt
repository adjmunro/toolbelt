package dev.toolbelt.catalogs

import com.intellij.openapi.util.text.StringUtil
import java.net.URI

/** What `content { }` says about a group or module. */
internal class ContentFilter(
    private val includes: List<(Coordinate) -> Boolean> = emptyList(),
    private val excludes: List<(Coordinate) -> Boolean> = emptyList(),
) {
    fun claims(coordinate: Coordinate) = includes.any { it(coordinate) }
    fun refuses(coordinate: Coordinate) = excludes.any { it(coordinate) }
    fun accepts(coordinate: Coordinate) = !refuses(coordinate) && (includes.isEmpty() || claims(coordinate))
}

internal class Repository(
    /** Null when the script builds the address in a way we can't read. */
    val url: String?,
    val filter: ContentFilter = ContentFilter(),
    /** Declared in `exclusiveContent`: nobody else may be asked for what it claims. */
    val exclusive: Boolean = false,
) {
    val isPublic: Boolean get() = url != null && PublicRepositories.isPublic(url)
}

/** The well-known public repositories. Tests point these at a local server. */
internal object PublicRepositories {
    const val CENTRAL_URL = "https://repo.maven.apache.org/maven2/"
    const val GOOGLE_URL = "https://dl.google.com/dl/android/maven2/"
    const val PLUGIN_PORTAL_URL = "https://plugins.gradle.org/m2/"

    @Volatile var central = CENTRAL_URL
    @Volatile var google = GOOGLE_URL
    @Volatile var pluginPortal = PLUGIN_PORTAL_URL

    private val HOSTS = setOf(
        "repo.maven.apache.org", "repo1.maven.org", "dl.google.com", "maven.google.com", "plugins.gradle.org",
        "jcenter.bintray.com", "jitpack.io", "www.jitpack.io", "oss.sonatype.org", "s01.oss.sonatype.org",
        "central.sonatype.com",
    )

    fun isPublic(url: String): Boolean =
        url == central || url == google || url == pluginPortal || host(url) in HOSTS

    /** The one address used for each public repository, however the project spells it. */
    fun canonical(url: String): String {
        val withSlash = url.trimEnd('/') + "/"
        return when (host(url)) {
            "repo.maven.apache.org", "repo1.maven.org" -> central
            "maven.google.com" -> google
            "dl.google.com" -> google
            "plugins.gradle.org" -> pluginPortal
            else -> withSlash
        }
    }

    private fun host(url: String): String? = runCatching { URI(url).host?.lowercase() }.getOrNull()

    private val GOOGLE_GROUPS = listOf(
        "androidx", "com.android", "com.google.android", "com.google.firebase", "com.google.gms", "com.google.mlkit",
        "com.google.ar", "com.google.ads", "com.google.ambient", "com.google.oboe", "com.google.prefab",
        "com.google.testing.platform", "com.crashlytics.sdk.android", "android.arch",
    )

    /** Published to Maven Central although the group belongs to Google Maven. */
    private val NOT_ON_GOOGLE = setOf(Coordinate("com.google.firebase", "firebase-admin"))

    /** Whether to expect an artefact on Google Maven, judging by its group. */
    fun looksGoogleHosted(coordinate: Coordinate): Boolean =
        coordinate !in NOT_ON_GOOGLE && GOOGLE_GROUPS.any { coordinate.group == it || coordinate.group.startsWith("$it.") }
}

/** Which repositories may be asked about one artefact, and in which order. */
internal class LookupPlan(
    /** Repositories the project itself uses for this artefact. Private ones come first. */
    val declared: List<Repository>,
    /**
     * Public repositories the project doesn't declare. Only for when every private repository has said it
     * doesn't have the artefact, because asking them tells an outsider the artefact's name.
     */
    val extra: List<String>,
) {
    companion object {
        fun of(coordinate: Coordinate, isPlugin: Boolean, repositories: List<Repository>): LookupPlan {
            val exclusive = repositories.filter { it.exclusive && it.filter.claims(coordinate) }
            if (exclusive.isNotEmpty()) return LookupPlan(exclusive, emptyList())

            val (public, private) = repositories.filterNot { it.exclusive }.partition { it.isPublic }
            val claimedPrivately = private.filter { it.filter.claims(coordinate) }
            if (claimedPrivately.isNotEmpty() && public.none { it.filter.claims(coordinate) }) {
                return LookupPlan(claimedPrivately, emptyList())
            }

            val google = PublicRepositories.looksGoogleHosted(coordinate)
            fun rank(url: String?) = when (url) {
                PublicRepositories.google -> if (google) 0 else 3
                PublicRepositories.pluginPortal -> if (isPlugin) 1 else 4
                PublicRepositories.central -> 2
                else -> 5
            }
            val declared = private.filter { it.filter.accepts(coordinate) } +
                public.filter { it.filter.accepts(coordinate) }.sortedBy { rank(it.url) }
            // A project that shuts a group out of a public repository doesn't want it asked for in public. That
            // covers the plugin portal too, which sends what it doesn't have on to Maven Central.
            val extra = if (public.any { it.filter.refuses(coordinate) }) emptyList() else {
                val known = repositories.mapTo(mutableSetOf()) { it.url }
                listOf(PublicRepositories.central, PublicRepositories.google, PublicRepositories.pluginPortal)
                    .filter { it !in known }.sortedBy { rank(it) }
            }
            return LookupPlan(declared, extra)
        }
    }
}

/** The repositories a build declares, for its dependencies and for its plugins. */
internal class DeclaredRepositories(val dependencies: List<Repository>, val plugins: List<Repository>) {
    operator fun plus(other: DeclaredRepositories) =
        DeclaredRepositories(dependencies + other.dependencies, plugins + other.plugins)

    companion object {
        val NONE = DeclaredRepositories(emptyList(), emptyList())
    }
}

/**
 * Reads `repositories { }` blocks out of a settings or build script, Kotlin or Groovy, from its text. The
 * synced model lists repositories too, but not their content filters, and those decide who may be asked.
 */
internal object RepositoryScripts {
    fun parse(script: String): DeclaredRepositories {
        val dependencies = mutableListOf<Repository>()
        val plugins = mutableListOf<Repository>()

        fun visit(statements: List<Statement>, inPlugins: Boolean, inBuildscript: Boolean) {
            for (statement in statements) when (statement.name) {
                // Where this build uploads to, not where it reads from.
                "publishing", "uploadArchives" -> continue
                "repositories" -> {
                    val found = statement.block.flatMap(::repositories)
                    if (inPlugins || inBuildscript) plugins += found
                    if (!inPlugins) dependencies += found
                }
                else -> visit(
                    statement.block,
                    inPlugins || statement.name == "pluginManagement",
                    inBuildscript || statement.name == "buildscript",
                )
            }
        }
        visit(Parser(tokens(script)).statements(), inPlugins = false, inBuildscript = false)
        return DeclaredRepositories(dependencies, plugins)
    }

    private fun repositories(statement: Statement): List<Repository> = when (statement.name) {
        "google" -> listOf(Repository(PublicRepositories.google, filter(statement.block)))
        "mavenCentral" -> listOf(Repository(PublicRepositories.central, filter(statement.block)))
        "gradlePluginPortal" -> listOf(Repository(PublicRepositories.pluginPortal, filter(statement.block)))
        "maven" -> maven(statement)
        "exclusiveContent" -> {
            val filter = filter(statement.block)
            statement.block.filter { it.name == "forRepository" || it.name == "forRepositories" }
                .flatMap { it.block.flatMap(::repositories) }
                // The repository may be a variable from elsewhere. The claim still holds without its address.
                .ifEmpty { listOf(Repository(null)) }
                .map { Repository(it.url, filter, exclusive = true) }
        }
        // mavenLocal, flatDir and ivy have no Maven metadata to fetch.
        else -> emptyList()
    }

    private fun maven(statement: Statement): List<Repository> {
        val content = statement.block.flatMap { if (it.name == "mavenContent") it.block else emptyList() }
        if (content.any { it.name == "snapshotsOnly" }) return emptyList()
        val address = statement.block.firstOrNull { it.name == "url" || it.name == "setUrl" }?.strings ?: statement.strings
        val url = address.firstOrNull()?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
        return listOf(Repository(url?.let(::clean), filter(statement.block)))
    }

    /** Drops `user:password@`, which must never leave the machine through us. */
    private fun clean(url: String): String =
        PublicRepositories.canonical(url.replace(Regex("^(https?://)[^/@]*@"), "$1"))

    private fun filter(block: List<Statement>): ContentFilter {
        val includes = mutableListOf<(Coordinate) -> Boolean>()
        val excludes = mutableListOf<(Coordinate) -> Boolean>()
        for (rule in block.filter { it.name in setOf("content", "mavenContent", "filter") }.flatMap { it.block }) {
            val target = if (rule.name.startsWith("include")) includes else if (rule.name.startsWith("exclude")) excludes else continue
            // A rule we can't read could be about anything. Treat it as matching, which only ever asks fewer servers.
            target += matcher(rule) ?: { true }
        }
        return ContentFilter(includes, excludes)
    }

    private fun matcher(rule: Statement): ((Coordinate) -> Boolean)? {
        val group = rule.strings.getOrNull(0) ?: return null
        val name = rule.strings.getOrNull(1)
        return when (rule.name.removePrefix("include").removePrefix("exclude")) {
            "Group" -> ({ it.group == group })
            "GroupAndSubgroups" -> ({ it.group == group || it.group.startsWith("$group.") })
            "GroupByRegex" -> regex(group)?.let { regex -> { regex.matches(it.group) } }
            "Module", "Version" -> name?.let { { c -> c.group == group && c.name == name } }
            "ModuleByRegex", "VersionByRegex" -> {
                val first = regex(group)
                val second = name?.let(::regex)
                if (first == null || second == null) null else ({ first.matches(it.group) && second.matches(it.name) })
            }
            else -> null
        }
    }

    private fun regex(text: String): Regex? = runCatching { Regex(text) }.getOrNull()

    /** A call or assignment, with the string literals it is given and the block that follows it. */
    private class Statement(val name: String, val strings: List<String?>, val block: List<Statement>)

    private sealed interface Token {
        class Word(val text: String) : Token
        /** Null text if the string is put together at run time. */
        class Text(val text: String?) : Token
        class Symbol(val char: Char) : Token
    }

    private class Parser(private val tokens: List<Token>) {
        private var position = 0

        private fun symbol(): Char? = (tokens.getOrNull(position) as? Token.Symbol)?.char

        fun statements(): List<Statement> {
            val result = mutableListOf<Statement>()
            while (position < tokens.size) {
                when (val token = tokens[position]) {
                    is Token.Word -> result += statement()
                    is Token.Symbol -> {
                        position++
                        if (token.char == '}') return result
                        // A block with no name of its own, such as a lambda in an argument.
                        if (token.char == '{') result += statements()
                    }
                    is Token.Text -> position++
                }
            }
            return result
        }

        private fun statement(): Statement {
            var name = ""
            val strings = mutableListOf<String?>()
            var depth = 0
            while (position < tokens.size) {
                when (val token = tokens[position]) {
                    is Token.Word -> if (depth == 0 && strings.isEmpty() && (name.isEmpty() || precededByDot())) name = token.text
                    is Token.Text -> strings += token.text
                    is Token.Symbol -> when (token.char) {
                        '(' -> depth++
                        ')' -> if (depth > 0) depth-- else return Statement(name, strings, emptyList())
                        '{' -> {
                            position++
                            val block = statements()
                            if (depth == 0) return Statement(name, strings, block)
                            continue
                        }
                        '}' -> return Statement(name, strings, emptyList())
                        '\n', ';' -> if (depth == 0) {
                            position++
                            return Statement(name, strings, emptyList())
                        }
                    }
                }
                position++
            }
            return Statement(name, strings, emptyList())
        }

        private fun precededByDot() = (tokens.getOrNull(position - 1) as? Token.Symbol)?.char == '.'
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
                    if (char in "(){};\n.") result += Token.Symbol(char)
                    i++
                }
            }
        }
        return result
    }

    private fun Int.orEnd(script: String) = if (this < 0) script.length else this
}
