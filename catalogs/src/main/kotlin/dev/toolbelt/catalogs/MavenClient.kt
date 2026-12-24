package dev.toolbelt.catalogs

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.util.JDOMUtil
import com.intellij.util.io.DigestUtil
import com.intellij.util.io.HttpRequests
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.jdom.Element
import java.io.IOException
import java.net.Authenticator
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.PasswordAuthentication
import java.net.URI
import java.net.URL
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap

/** What one repository said about one artefact. */
internal sealed interface Answer {
    data class Found(val versions: Set<String>) : Answer
    /** The repository definitely doesn't have it. */
    data object Missing : Answer
    /** No usable answer: offline, a server error, or a login is needed. */
    data object Unknown : Answer
}

/**
 * Reads Maven metadata and POMs. Every request this module makes goes through [fetch]. Answers are kept in
 * memory and on disk under the IDE's system folder.
 */
@Service
internal class MavenClient {
    private class Cached(val answer: Answer, val time: Long)

    private val memory = ConcurrentHashMap<String, Cached>()
    private val parallel = Semaphore(MAX_PARALLEL)

    @Volatile var folder: Path = PathManager.getSystemDir().resolve("toolbelt/maven-metadata")
    @Volatile var clock: () -> Long = System::currentTimeMillis

    /**
     * The versions of [coordinate] in [repository]. While not [online] only the cache is used, however old it
     * is, because a stale list beats none when it can't be refreshed.
     */
    suspend fun versions(repository: String, coordinate: Coordinate, online: () -> Boolean): Answer {
        val address = metadataUrl(repository, coordinate)
        val cached = memory[address] ?: withContext(Dispatchers.IO) { read(address) }?.also { memory[address] = it }
        if (cached != null && (!online() || clock() - cached.time < lifetime(cached.answer))) return cached.answer
        if (!online()) return Answer.Unknown

        val answer = try {
            fetch(address, online)?.let { Answer.Found(parseVersions(it)) } ?: Answer.Missing
        } catch (_: WentOffline) {
            return cached?.answer ?: Answer.Unknown
        } catch (e: IOException) {
            LOG.debug("No metadata from $address", e)
            // Don't let a dropped connection throw away what we knew.
            if (cached != null && cached.answer != Answer.Unknown) return cached.answer
            Answer.Unknown
        }
        val entry = Cached(answer, clock())
        memory[address] = entry
        if (answer != Answer.Unknown) withContext(Dispatchers.IO) { write(address, entry) }
        return answer
    }

    /** The POM of one version, or null if there is none or it can't be read. */
    suspend fun pom(repository: String, coordinate: Coordinate, version: String, online: () -> Boolean): Element? {
        val address = "${folderUrl(repository, coordinate)}$version/${coordinate.name}-$version.pom"
        return try {
            fetch(address, online)?.let(::parseXml)
        } catch (e: IOException) {
            LOG.debug("No POM from $address", e)
            null
        }
    }

    fun forget() {
        memory.clear()
    }

    /** Null means the server said it doesn't exist. */
    private suspend fun fetch(address: String, online: () -> Boolean): ByteArray? = parallel.withPermit {
        // The wait for a turn can be long enough to switch the network off in.
        if (!online()) throw WentOffline()
        withContext(Dispatchers.IO) {
            ApplicationManager.getApplication().assertReadAccessNotAllowed()
            checkTestsStayLocal(address)
            try {
                HttpRequests.request(address)
                    .connectTimeout(TIMEOUT_MS)
                    .readTimeout(TIMEOUT_MS)
                    // HttpRequests uses the IDE's proxy settings. The rest names neither the user nor the IDE.
                    .userAgent("Toolbelt")
                    .tuner { (it as? HttpURLConnection)?.setAuthenticator(ProxyOnlyAuthenticator) }
                    .connect { request ->
                        request.inputStream.use { it.readNBytes(MAX_BYTES + 1) }
                            .also { if (it.size > MAX_BYTES) throw IOException("Too large: $address") }
                    }
            } catch (e: HttpRequests.HttpStatusException) {
                if (e.statusCode == HttpURLConnection.HTTP_NOT_FOUND || e.statusCode == HttpURLConnection.HTTP_GONE) null else throw e
            }
        }
    }

    private fun checkTestsStayLocal(address: String) {
        if (!ApplicationManager.getApplication().isUnitTestMode) return
        if (URI(address).host != "127.0.0.1") throw IOException("Tests must not reach $address")
    }

    private fun parseVersions(bytes: ByteArray): Set<String> =
        parseXml(bytes).getChild("versioning")?.getChild("versions")?.getChildren("version").orEmpty()
            .mapNotNullTo(LinkedHashSet()) { it.textTrim.ifEmpty { null } }

    private fun parseXml(bytes: ByteArray): Element = try {
        JDOMUtil.load(bytes)
    } catch (e: Exception) {
        throw IOException("Not XML", e)
    }

    private fun lifetime(answer: Answer): Long = when (answer) {
        is Answer.Found -> FOUND_LIFETIME
        Answer.Missing -> MISSING_LIFETIME
        Answer.Unknown -> UNKNOWN_LIFETIME
    }.toMillis()

    // One small text file per address: the time, the address, then a version per line. A missing artefact has
    // no versions.
    private fun cacheFile(address: String): Path = folder.resolve(DigestUtil.sha256Hex(address.toByteArray()) + ".txt")

    private fun read(address: String): Cached? = try {
        val lines = Files.readAllLines(cacheFile(address))
        val time = lines.getOrNull(0)?.toLongOrNull()
        if (time == null || lines.getOrNull(1) != address) null else {
            val versions = lines.drop(2).filterTo(LinkedHashSet()) { it.isNotBlank() }
            Cached(if (versions.isEmpty()) Answer.Missing else Answer.Found(versions), time)
        }
    } catch (_: IOException) {
        null
    }

    private fun write(address: String, cached: Cached) {
        try {
            Files.createDirectories(folder)
            val versions = (cached.answer as? Answer.Found)?.versions.orEmpty()
            val temporary = Files.createTempFile(folder, "metadata", ".tmp")
            Files.write(temporary, listOf(cached.time.toString(), address) + versions)
            Files.move(temporary, cacheFile(address), StandardCopyOption.REPLACE_EXISTING)
        } catch (e: IOException) {
            LOG.debug("Can't cache $address", e)
        }
    }

    private fun folderUrl(repository: String, coordinate: Coordinate): String =
        "$repository${path(coordinate.group.replace('.', '/'))}/${path(coordinate.name)}/"

    private fun metadataUrl(repository: String, coordinate: Coordinate) =
        folderUrl(repository, coordinate) + "maven-metadata.xml"

    private fun path(text: String): String = URI(null, null, "/$text", null).rawPath.removePrefix("/")

    private class WentOffline : IOException()

    /** Lets the IDE answer a proxy's login, and answers no one else's. */
    private object ProxyOnlyAuthenticator : Authenticator() {
        override fun requestPasswordAuthenticationInstance(
            host: String?, addr: InetAddress?, port: Int, protocol: String?, prompt: String?, scheme: String?,
            url: URL?, reqType: RequestorType?,
        ): PasswordAuthentication? {
            if (reqType != RequestorType.PROXY) return null
            return getDefault()?.requestPasswordAuthenticationInstance(host, addr, port, protocol, prompt, scheme, url, reqType)
        }
    }

    companion object {
        private val LOG = logger<MavenClient>()
        const val MAX_PARALLEL = 4
        private const val TIMEOUT_MS = 10_000
        private const val MAX_BYTES = 8 * 1024 * 1024
        val FOUND_LIFETIME: Duration = Duration.ofHours(12)
        private val MISSING_LIFETIME = Duration.ofDays(1)
        private val UNKNOWN_LIFETIME = Duration.ofMinutes(15)

        fun getInstance(): MavenClient = service()
    }
}
