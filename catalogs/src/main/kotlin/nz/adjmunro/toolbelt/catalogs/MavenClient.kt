package nz.adjmunro.toolbelt.catalogs

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.util.io.NioFiles
import com.intellij.util.io.DigestUtil
import com.intellij.util.io.HttpRequests
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.Authenticator
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.PasswordAuthentication
import java.net.URI
import java.net.URISyntaxException
import java.net.URL
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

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

    @Volatile var folder: Path = PathManager.getSystemDir().resolve("toolbelt/maven-versions")
    @Volatile var clock: () -> Long = System::currentTimeMillis

    /** The longest one answer may take, redirects included. */
    @Volatile var deadline: Duration = Duration.ofSeconds(20)

    /** Sees every request before it goes out. For tests. */
    @Volatile var beforeRequest: (URI) -> Unit = {}

    private val isTidied = AtomicBoolean()

    /**
     * The versions of [coordinate] in [repository]. While not [online] only the cache is used, however old it
     * is, because a stale list beats none when it can't be refreshed.
     */
    suspend fun versions(repository: String, coordinate: Coordinate, online: () -> Boolean): Answer {
        val address = metadataUrl(repository, coordinate)
        if (isTidied.compareAndSet(false, true)) withContext(Dispatchers.IO) { tidy() }
        val cached = memory[address] ?: withContext(Dispatchers.IO) { read(address) }?.also { memory[address] = it }
        if (cached != null && (!online() || clock() - cached.time < lifetime(cached.answer))) return cached.answer
        if (!online()) return Answer.Unknown

        val answer = try {
            fetch(address, repository, online)?.let { Answer.Found(MavenXml.versions(it)) } ?: Answer.Missing
        } catch (_: WentOffline) {
            return cached?.answer ?: Answer.Unknown
        } catch (e: IOException) {
            LOG.debug("No metadata for $coordinate: ${e.message}")
            // Don't let a dropped connection throw away what we knew.
            if (cached != null && cached.answer != Answer.Unknown) return cached.answer
            Answer.Unknown
        }
        val entry = Cached(answer, clock())
        memory[address] = entry
        if (answer != Answer.Unknown) withContext(Dispatchers.IO) { write(address, entry) }
        return answer
    }

    /** The POM of one version, as [MavenXml.pom] gives it, or null if there is none or it can't be read. */
    suspend fun pom(repository: String, coordinate: Coordinate, version: String, online: () -> Boolean): Map<String, String>? {
        val address = folderUrl(repository, coordinate) + path(version) + "/" + path("${coordinate.name}-$version.pom")
        return try {
            fetch(address, repository, online)?.let(MavenXml::pom)
        } catch (e: IOException) {
            LOG.debug("No POM for $coordinate: ${e.message}")
            null
        }
    }

    fun forget() {
        memory.clear()
        isTidied.set(false)
    }

    /** Null means the server said it doesn't exist. Error messages must not hold the address, which may be a secret. */
    private suspend fun fetch(address: String, repository: String, online: () -> Boolean): ByteArray? = parallel.withPermit {
        withContext(Dispatchers.IO) {
            ApplicationManager.getApplication().assertReadAccessNotAllowed()
            val job = coroutineContext.job
            val end = System.nanoTime() + deadline.toNanos()
            val isPublic = PublicRepositories.isPublic(repository)
            var next = URI(address)
            repeat(MAX_REDIRECTS + 1) {
                // The wait for a turn can be long enough to switch the network off in.
                if (!online()) throw WentOffline()
                checkTestsStayLocal(next)
                beforeRequest(next)
                when (val reply = hangingUpAt(end) { request(next, end, job, it) }) {
                    is Reply.Body -> return@withContext reply.bytes
                    is Reply.MovedTo -> next = follow(next, reply.location, isPublic)
                }
            }
            throw IOException("Too many redirects")
        }
    }

    private sealed interface Reply {
        class Body(val bytes: ByteArray?) : Reply
        class MovedTo(val location: String?) : Reply
    }

    private class Wait {
        @Volatile var connection: HttpURLConnection? = null
        @Volatile var isOver = false
    }

    /**
     * Runs [request], and closes its connection if there are no headers by [end] or the lookup is cancelled.
     * Java waits for headers in one call, with a timeout that starts again with every byte.
     */
    private suspend fun hangingUpAt(end: Long, request: (Wait) -> Reply): Reply = coroutineScope {
        val waiting = Wait()
        val watchdog = launch(Dispatchers.Default) {
            try {
                delay(TimeUnit.NANOSECONDS.toMillis(end - System.nanoTime()))
            } finally {
                withContext(NonCancellable) {
                    // Java may try once more on a new connection.
                    while (!waiting.isOver) {
                        waiting.connection?.disconnect()
                        delay(50)
                    }
                }
            }
        }
        try {
            request(waiting)
        } finally {
            waiting.isOver = true
            watchdog.cancel()
        }
    }

    private fun request(address: URI, end: Long, job: Job, waiting: Wait): Reply {
        val timeout = minOf(TIMEOUT_MS.toLong(), TimeUnit.NANOSECONDS.toMillis(end - System.nanoTime())).toInt()
        if (timeout <= 0) throw IOException("Took too long")
        return HttpRequests.request(address.toString())
            .connectTimeout(timeout)
            .readTimeout(timeout)
            .followRedirects(false)
            .throwStatusCodeException(false)
            // HttpRequests uses the IDE's proxy settings. The rest names neither the user nor the IDE.
            .userAgent("Toolbelt")
            .tuner {
                it as HttpURLConnection
                it.setAuthenticator(ProxyOnlyAuthenticator)
                waiting.connection = it
            }
            .connect { request ->
                val connection = request.connection as HttpURLConnection
                val status = connection.responseCode
                waiting.isOver = true
                when (status) {
                    HttpURLConnection.HTTP_OK -> Reply.Body(request.inputStream.use { read(it, end, job) })
                    HttpURLConnection.HTTP_NOT_FOUND, HttpURLConnection.HTTP_GONE -> Reply.Body(null)
                    301, 302, 303, 307, 308 -> Reply.MovedTo(connection.getHeaderField("Location"))
                    else -> throw IOException("Status $status")
                }
            }
    }

    /** In pieces, because the read timeout starts again with every byte a slow server sends. */
    private fun read(stream: InputStream, end: Long, job: Job): ByteArray {
        val result = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        while (true) {
            job.ensureActive()
            if (System.nanoTime() > end) throw IOException("Took too long")
            val count = stream.read(buffer)
            if (count < 0) return result.toByteArray()
            result.write(buffer, 0, count)
            if (result.size() > MAX_BYTES) throw IOException("Too large")
        }
    }

    /**
     * Where a redirect may lead. The plugin portal sends what it doesn't host to Maven Central, so a public
     * repository may point at another one. A private one may only move things around on its own host.
     */
    private fun follow(from: URI, location: String?, isPublic: Boolean): URI {
        val to = try {
            from.resolve(URI(location ?: throw IOException("Redirect to nowhere")))
        } catch (_: URISyntaxException) {
            throw IOException("Redirect to nonsense")
        }
        val host = to.host?.lowercase()
        val isSafe = to.scheme == "https" || to.scheme == "http" && from.scheme == "http"
        val isAllowedHost = host != null && (host == from.host.lowercase() || isPublic && PublicRepositories.isPublicHost(host))
        if (!isSafe || !isAllowedHost || to.userInfo != null) throw IOException("Redirect not allowed")
        return to
    }

    private fun checkTestsStayLocal(address: URI) {
        if (!ApplicationManager.getApplication().isUnitTestMode) return
        if (address.host != "127.0.0.1" && address.host != "localhost") throw IOException("Tests must not reach ${address.host}")
    }

    private fun lifetime(answer: Answer): Long = when (answer) {
        is Answer.Found -> FOUND_LIFETIME
        Answer.Missing -> MISSING_LIFETIME
        Answer.Unknown -> UNKNOWN_LIFETIME
    }.toMillis()

    // One small text file per address, named after its hash, because an address can have a secret in its path. The
    // time comes first, then a version per line. A missing artefact has no versions.
    private fun cacheFile(address: String): Path = folder.resolve(DigestUtil.sha256Hex(address.toByteArray()) + SUFFIX)

    private fun read(address: String): Cached? = try {
        val lines = Files.readAllLines(cacheFile(address))
        lines.firstOrNull()?.toLongOrNull()?.let { time ->
            val versions = lines.drop(1).filterTo(LinkedHashSet()) { it.isNotBlank() }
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
            Files.write(temporary, listOf(cached.time.toString()) + versions)
            Files.move(temporary, cacheFile(address), StandardCopyOption.REPLACE_EXISTING)
        } catch (e: IOException) {
            LOG.debug("Can't write to the cache: ${e.javaClass.name}")
        }
    }

    /** Removes what nobody has refreshed for a month, and the first version's cache, which could hold passwords. */
    private fun tidy() {
        try {
            NioFiles.deleteRecursively(folder.resolveSibling(OLD_FOLDER))
            if (!Files.isDirectory(folder)) return
            val oldest = clock() - CACHE_LIFETIME.toMillis()
            Files.newDirectoryStream(folder).use { files ->
                files.filter { Files.getLastModifiedTime(it).toMillis() < oldest }.forEach(Files::deleteIfExists)
            }
        } catch (e: IOException) {
            LOG.debug("Can't tidy the cache: ${e.javaClass.name}")
        }
    }

    fun folderUrl(repository: String, coordinate: Coordinate): String =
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
        const val OLD_FOLDER = "maven-metadata"
        private const val SUFFIX = ".txt"
        private const val TIMEOUT_MS = 5_000
        private const val MAX_REDIRECTS = 5

        /** Metadata of a library with a thousand versions is around 40 KB. */
        private const val MAX_BYTES = 2 * 1024 * 1024
        private val CACHE_LIFETIME = Duration.ofDays(30)
        val FOUND_LIFETIME: Duration = Duration.ofHours(12)
        private val MISSING_LIFETIME = Duration.ofDays(1)
        private val UNKNOWN_LIFETIME = Duration.ofMinutes(15)

        fun getInstance(): MavenClient = service()
    }
}
