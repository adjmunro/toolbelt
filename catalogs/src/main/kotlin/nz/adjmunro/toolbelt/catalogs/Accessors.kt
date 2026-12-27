package nz.adjmunro.toolbelt.catalogs

import org.jetbrains.kotlin.psi.psiUtil.quoteIfNeeded

/**
 * Gradle's rules for turning an alias into an accessor. `-`, `_` and `.` all separate segments. The
 * generated class has a getter per segment, so only the first letter's case is lost: the alias `foo-Bar`
 * is reached as `libs.foo.bar`.
 */
internal object Accessors {
    private val SEPARATOR = Regex("[_.\\-]")

    /** Gradle compares aliases, `version.ref` and bundle entries in this form. */
    fun normalise(alias: String): String = alias.replace(SEPARATOR, ".")

    /** The accessor a build script would use, without the catalogue's name: `foo.bar`. */
    fun accessor(alias: String): String =
        alias.split(SEPARATOR).joinToString(".") { propertyName(it) }

    /** `libs.play.core`, with a segment in backticks if it is a word that Kotlin keeps for itself, such as `object`. */
    fun inKotlin(names: List<String>): String = names.joinToString(".") { it.quoteIfNeeded() }

    /**
     * What Kotlin calls the property behind `get` plus the capitalised segment. Groovy keeps `getURL` as
     * `URL` where Kotlin says `url`, so put a script's accessor through [accessor] too before comparing.
     */
    private fun propertyName(segment: String): String {
        if (segment.isEmpty()) return segment
        val name = segment.replaceFirstChar { it.uppercaseChar() }
        val capitals = name.takeWhile { it.isUpperCase() }.length
        return when {
            capitals == name.length -> name.lowercase()
            capitals <= 1 -> name.replaceFirstChar { it.lowercaseChar() }
            // getURLParser is urlParser.
            else -> name.take(capitals - 1).lowercase() + name.drop(capitals - 1)
        }
    }
}
