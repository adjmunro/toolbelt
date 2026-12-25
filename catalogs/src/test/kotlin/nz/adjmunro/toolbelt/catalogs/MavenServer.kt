package nz.adjmunro.toolbelt.catalogs

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** A local stand-in for every Maven repository. Remembers what it was asked. */
class MavenServer : AutoCloseable {
    class Request(val path: String, val headers: Map<String, List<String>>)

    val requests = CopyOnWriteArrayList<Request>()
    val paths: List<String> get() = requests.map { it.path }

    /** While set, requests are counted but get no answer until it opens. */
    @Volatile var gate: CountDownLatch? = null

    /** Answers by path that don't fit the usual pattern. */
    val special = ConcurrentHashMap<String, (HttpExchange) -> Unit>()

    private val pages = ConcurrentHashMap<String, String>()
    private val statuses = ConcurrentHashMap<String, Int>()
    private val threads = Executors.newCachedThreadPool()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = threads
        createContext("/") { exchange ->
            val path = exchange.requestURI.path
            requests += Request(path, exchange.requestHeaders.toMap())
            gate?.await(30, TimeUnit.SECONDS)
            special[path]?.let { answer ->
                // The client may hang up half way, which is what some tests are about.
                runCatching { answer(exchange) }
                exchange.close()
                return@createContext
            }
            val status = statuses.entries.firstOrNull { path.startsWith(it.key) }?.value ?: if (pages.containsKey(path)) 200 else 404
            val body = pages[path]?.takeIf { status == 200 }.orEmpty().toByteArray()
            if (status == 401) exchange.responseHeaders.add("WWW-Authenticate", "Basic realm=\"corp\"")
            exchange.sendResponseHeaders(status, if (body.isEmpty()) -1 else body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        start()
    }

    fun url(repository: String, host: String = "127.0.0.1") = "http://$host:${server.address.port}/$repository/"

    fun metadataPath(repository: String, coordinate: String): String {
        val (group, name) = coordinate.split(":")
        return "/$repository/${group.replace('.', '/')}/$name/maven-metadata.xml"
    }

    fun redirect(path: String, to: String, status: Int = 302) {
        special[path] = { exchange ->
            exchange.responseHeaders.add("Location", to)
            exchange.sendResponseHeaders(status, -1)
        }
    }

    fun publish(repository: String, coordinate: String, vararg versions: String) {
        pages[metadataPath(repository, coordinate)] =
            "<metadata><versioning><versions>${versions.joinToString("") { "<version>$it</version>" }}</versions></versioning></metadata>"
    }

    fun pom(repository: String, coordinate: String, body: String) {
        val (group, name, version) = coordinate.split(":")
        pages["/$repository/${group.replace('.', '/')}/$name/$version/$name-$version.pom"] =
            "<project xmlns=\"http://maven.apache.org/POM/4.0.0\">$body</project>"
    }

    /** Answers everything in [repository] with [status]. */
    fun fail(repository: String, status: Int) {
        statuses["/$repository/"] = status
    }

    fun clearFailures() = statuses.clear()

    override fun close() {
        server.stop(0)
        threads.shutdownNow()
    }
}
