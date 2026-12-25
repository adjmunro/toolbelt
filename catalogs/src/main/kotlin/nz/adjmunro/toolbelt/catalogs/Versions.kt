package nz.adjmunro.toolbelt.catalogs

/** Version ordering and stability. Pure string logic, no IDE types. */
internal object Versions {
    private val PART = Regex("[0-9]+|[A-Za-z]+")

    /** Words that mark a pre-release. A, b and m only count with a number after them. */
    private val PRE_RELEASE = setOf(
        "alpha", "beta", "rc", "cr", "milestone", "snapshot", "dev", "eap", "ea", "preview", "pre", "canary",
        "nightly", "incubating", "experimental", "unstable",
    )
    private val SHORT_PRE_RELEASE = setOf("a", "b", "m")

    /** Words that say nothing more than "this is the release". */
    private val RELEASE = setOf("final", "ga", "release")

    /** Gradle's order for the words it knows. Any other word sorts between dev and rc. */
    private val WORD_RANK = mapOf("dev" to 0, "rc" to 2, "snapshot" to 3, "final" to 4, "ga" to 5, "release" to 6, "sp" to 7)

    private fun parts(version: String): List<String> = PART.findAll(version).map { it.value }.toList()

    private fun isNumber(part: String) = part[0].isDigit()

    /** The order Gradle uses when it picks the newer of two versions. */
    val ORDER: Comparator<String> = Comparator { left, right ->
        val a = parts(left)
        val b = parts(right)
        for (i in 0 until minOf(a.size, b.size)) {
            val result = comparePart(a[i], b[i])
            if (result != 0) return@Comparator result
        }
        // 1.0.1 is newer than 1.0, and 1.0-rc is older than 1.0.
        when {
            a.size > b.size -> if (isNumber(a[b.size])) 1 else -1
            a.size < b.size -> if (isNumber(b[a.size])) -1 else 1
            else -> 0
        }
    }

    private fun comparePart(a: String, b: String): Int = when {
        isNumber(a) && isNumber(b) -> {
            val x = a.trimStart('0')
            val y = b.trimStart('0')
            if (x.length != y.length) x.length.compareTo(y.length) else x.compareTo(y)
        }
        isNumber(a) -> 1
        isNumber(b) -> -1
        else -> {
            val x = a.lowercase()
            val y = b.lowercase()
            val rank = (WORD_RANK[x] ?: 1).compareTo(WORD_RANK[y] ?: 1)
            if (rank != 0) rank else x.compareTo(y)
        }
    }

    fun isStable(version: String): Boolean {
        val parts = parts(version).map { it.lowercase() }
        return parts.withIndex().none { (i, part) ->
            part in PRE_RELEASE || part in SHORT_PRE_RELEASE && parts.getOrNull(i + 1)?.let(::isNumber) == true
        }
    }

    private val EXACT = Regex("[A-Za-z0-9][A-Za-z0-9._-]*")

    /**
     * One exact version, as opposed to `1.+`, `[1.0, 2.0[` or `latest.release`. Strict about characters, because
     * versions from a server get written into the catalogue.
     */
    fun isExact(version: String): Boolean =
        EXACT.matches(version) && version.any(Char::isDigit) && !version.startsWith("latest.")

    /** What a version says besides "this is number so and so". */
    private data class Shape(
        /**
         * Everything before a second version, as in KSP's `2.1.0-1.0.28`, which only works with Kotlin 2.1.0.
         * With it comes the start of the second one, because a library may put its own version first.
         */
        val pinnedTo: String?,
        /** `jre8`, `android`, `kotlin-1.9`: words that aren't about stability, with the numbers that follow them. */
        val flavour: List<String>,
    )

    private val TOKEN = Regex("([._-]*)([0-9]+|[A-Za-z]+)")

    private fun shape(version: String): Shape {
        val tokens = TOKEN.findAll(version).toList()
        val words = tokens.map { it.groupValues[2].lowercase() }
        var i = words.indices.firstOrNull { !isNumber(words[it]) || it > 0 && tokens[it].groupValues[1] != "." } ?: words.size
        var pinnedTo: String? = null
        val flavour = mutableListOf<String>()
        while (i < words.size) {
            val word = words[i]
            // This number and the ones joined to it by dots.
            fun numbersFrom(start: Int): Int =
                if (start >= words.size || !isNumber(words[start])) start
                else (start + 1 until words.size).firstOrNull { !isNumber(words[it]) || tokens[it].groupValues[1] != "." } ?: words.size
            if (isNumber(word)) {
                val end = numbersFrom(i)
                if (flavour.isEmpty() && pinnedTo == null) {
                    pinnedTo = version.substring(0, tokens[i].range.first) + "-" + words.subList(i, end).dropLast(1).joinToString(".")
                } else flavour += words.subList(i, end)
                i = end
            } else {
                val next = numbersFrom(i + 1)
                val isPreRelease = word in PRE_RELEASE || word in SHORT_PRE_RELEASE && next > i + 1
                when {
                    // `RC-1.0.28` is a release candidate followed by a second version. `rc.1` and `RC-1` are just numbered.
                    isPreRelease && next - i > 2 && tokens[i + 1].groupValues[1] == "-" -> i++
                    isPreRelease -> i = next
                    word in RELEASE -> i++
                    else -> {
                        flavour += words.subList(i, next)
                        i = next
                    }
                }
            }
        }
        return Shape(pinnedTo, flavour)
    }

    /**
     * Versions named after a date, such as `20030203.000550`, which commons-io published before 2.0. They beat
     * every other number, so going from one scheme to the other proves nothing.
     */
    private fun dateDigits(version: String): Int =
        (parts(version).firstOrNull()?.trimStart('0')?.length ?: 0).let { if (it >= 4) it else 0 }

    /** Whether [other] is a version for this very version, as KSP's `2.1.0-1.0.28` is for Kotlin 2.1.0. */
    fun isPinnedTo(other: String, version: String): Boolean =
        isExact(other) && shape(other).pinnedTo?.startsWith("$version-") == true

    data class Offer(val stable: String?, val preRelease: String?) {
        val best: String get() = stable ?: preRelease!!
    }

    /**
     * Versions newer than [current] that exist in every one of [available], or null if there are none.
     * A pre-release is offered on top of a stable one only if it is newer still.
     */
    fun offer(current: String, available: List<Set<String>>, preReleases: Boolean): Offer? {
        if (available.isEmpty() || !isExact(current)) return null
        val shape = shape(current)
        val newer = available.reduce { common, next -> common intersect next }.filter {
            isExact(it) && !it.contains("SNAPSHOT", ignoreCase = true) && ORDER.compare(it, current) > 0 &&
                shape(it) == shape && dateDigits(it) == dateDigits(current)
        }
        val stable = newer.filter(::isStable).maxWithOrNull(ORDER)
        val pre = if (preReleases || !isStable(current)) newer.filterNot(::isStable).maxWithOrNull(ORDER) else null
        val worthwhilePre = pre?.takeIf { stable == null || ORDER.compare(it, stable) > 0 }
        return if (stable == null && worthwhilePre == null) null else Offer(stable, worthwhilePre)
    }
}
