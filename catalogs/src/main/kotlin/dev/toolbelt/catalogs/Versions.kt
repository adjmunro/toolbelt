package dev.toolbelt.catalogs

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

    /** One exact version, as opposed to `1.+`, `[1.0, 2.0[` or `latest.release`. */
    fun isExact(version: String): Boolean =
        version.isNotBlank() && version[0].isLetterOrDigit() && version.none { it in "+[](), !$" } && !version.startsWith("latest.")

    /**
     * What is left once numbers and stability words are gone: `jre` for Guava's `33.0-jre`. A version of
     * another flavour isn't an upgrade.
     */
    private fun flavour(version: String): Set<String> {
        val parts = parts(version).map { it.lowercase() }
        return parts.filterIndexedTo(mutableSetOf()) { i, part ->
            !isNumber(part) && part !in PRE_RELEASE && part !in RELEASE &&
                !(part in SHORT_PRE_RELEASE && parts.getOrNull(i + 1)?.let(::isNumber) == true)
        }
    }

    /** `20030203.000550`, which commons-io published before 2.0 and which would beat every real version. */
    private fun isDate(version: String): Boolean = (parts(version).firstOrNull()?.length ?: 0) >= 8

    data class Offer(val stable: String?, val preRelease: String?) {
        val best: String get() = stable ?: preRelease!!
    }

    /**
     * Versions newer than [current] that exist in every one of [available], or null if there are none.
     * A pre-release is offered on top of a stable one only if it is newer still.
     */
    fun offer(current: String, available: List<Set<String>>, preReleases: Boolean): Offer? {
        if (available.isEmpty() || !isExact(current)) return null
        val flavour = flavour(current)
        val newer = available.reduce { common, next -> common intersect next }.filter {
            isExact(it) && !it.contains("SNAPSHOT", ignoreCase = true) && ORDER.compare(it, current) > 0 &&
                flavour(it) == flavour && (isDate(current) || !isDate(it))
        }
        val stable = newer.filter(::isStable).maxWithOrNull(ORDER)
        val pre = if (preReleases || !isStable(current)) newer.filterNot(::isStable).maxWithOrNull(ORDER) else null
        val worthwhilePre = pre?.takeIf { stable == null || ORDER.compare(it, stable) > 0 }
        return if (stable == null && worthwhilePre == null) null else Offer(stable, worthwhilePre)
    }
}
