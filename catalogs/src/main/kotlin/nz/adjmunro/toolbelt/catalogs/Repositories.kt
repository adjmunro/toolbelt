package nz.adjmunro.toolbelt.catalogs

import java.net.URI
import java.net.URISyntaxException
import java.nio.file.Files
import java.nio.file.Path

/** Whether a repository is meant to have an artefact. */
internal enum class Verdict { YES, NO, UNSURE }

/** What `content { }` says about a group or module. */
internal class ContentFilter(
    private val includes: List<(Coordinate) -> Boolean> = emptyList(),
    private val excludes: List<(Coordinate) -> Boolean> = emptyList(),
    /** There are rules we can't read, and they could be about anything. */
    private val isUnclear: Boolean = false,
) {
    fun verdict(coordinate: Coordinate): Verdict = when {
        excludes.any { it(coordinate) } -> Verdict.NO
        isUnclear -> Verdict.UNSURE
        includes.isEmpty() || includes.any { it(coordinate) } -> Verdict.YES
        else -> Verdict.NO
    }
}

/** Cleans repository addresses, whether they come from a script or from the synced model. */
internal object RepositoryAddress {
    /**
     * The address without its user name and password, ending in a slash. Null for one we can't or won't use,
     * which includes any with a query, since that is where a token would be.
     */
    fun clean(raw: String): String? {
        val match = ADDRESS.matchEntire(raw.trim()) ?: return null
        val (scheme, authority, path) = match.destructured
        val host = authority.substringAfterLast('@')
        // A password with a slash in it spills over into the path.
        if ('@' in path) return null
        val uri = try {
            URI("${scheme.lowercase()}://${host.lowercase()}${path.trimEnd('/')}/")
        } catch (_: URISyntaxException) {
            return null
        }
        if (uri.host == null || uri.port == 0 || uri.port > 65_535) return null
        return PublicRepositories.canonical(uri.toString())
    }

    private val ADDRESS = Regex("(?i)(https?)://([^/?#\\\\]+)([^?#\\\\]*)")
}

/** One entry of a `repositories { }` block. */
internal class Repository(
    /** From [RepositoryAddress.clean]. Null if it can't be known, or isn't something we can ask. */
    val url: String?,
    val filter: ContentFilter = ContentFilter(),
    /** Declared in `exclusiveContent`: nobody else may be asked for what it claims. */
    val exclusive: Boolean = false,
    /** A Maven repository on this machine, such as `mavenLocal()`. */
    val folder: Path? = null,
) {
    val isPublic: Boolean get() = url != null && PublicRepositories.isPublic(url)

    /** Whether [folder] has the artefact, in any version. Touches the disk. */
    fun holds(coordinate: Coordinate): Boolean =
        folder != null && Files.exists(folder.resolve(coordinate.group.replace('.', '/')).resolve(coordinate.name))

    companion object {
        val UNKNOWN = Repository(null)
    }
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
        "plugins-artifacts.gradle.org", "jitpack.io", "www.jitpack.io", "oss.sonatype.org", "s01.oss.sonatype.org",
        "central.sonatype.com",
    )

    fun isPublic(url: String): Boolean =
        url == central || url == google || url == pluginPortal || host(url) in HOSTS

    /** Whether a public repository may send us on to this host. */
    fun isPublicHost(host: String): Boolean =
        host in HOSTS || host == host(central) || host == host(google) || host == host(pluginPortal)

    /** The one address used for each public repository, however the project spells it. */
    fun canonical(url: String): String = when (url.replaceFirst("http://", "https://")) {
        CENTRAL_URL, "https://repo1.maven.org/maven2/" -> central
        GOOGLE_URL, "https://maven.google.com/", "https://dl.google.com/android/maven2/" -> google
        PLUGIN_PORTAL_URL -> pluginPortal
        else -> url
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

/** What to do about one artefact with the repositories a project declares. */
internal object LookupPlan {
    /**
     * The repositories to go through, in the project's own order. The caller stops at the first one that has the
     * artefact, that doesn't answer, or that is private: Gradle would go on after a private one says no, but
     * Gradle has a login and gets a true answer.
     */
    fun of(coordinate: Coordinate, repositories: List<Repository>): List<Repository> {
        val claimed = repositories.filter { it.exclusive && it.filter.verdict(coordinate) != Verdict.NO }
        val result = mutableListOf<Repository>()
        for (repository in claimed.ifEmpty { repositories.filterNot { it.exclusive } }) {
            when (repository.filter.verdict(coordinate)) {
                Verdict.NO -> continue
                Verdict.YES -> result += repository
                Verdict.UNSURE -> {
                    // A private repository may be asked anyway. A public one may be the very one the rules keep it from.
                    if (!repository.isPublic) result += repository
                    break
                }
            }
        }
        return result
    }
}
