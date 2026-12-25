package nz.adjmunro.toolbelt.catalogs

import kotlinx.coroutines.runBlocking
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.nio.file.attribute.FileTime
import java.time.Duration
import kotlin.concurrent.thread

/** The client against servers that behave badly, and its cache. */
class MavenClientTest : NetworkTestCase() {
    private val client get() = MavenClient.getInstance()
    private val library = Coordinate("a", "b")
    private val path = "/a/b/maven-metadata.xml"

    private fun ask(address: String = server.url("corp"), online: Boolean = true) = runBlocking { client.versions(address, library) { online } }

    // Redirects.

    fun `test a private repository can't send us to another host`() {
        server.publish("elsewhere", "a:b", "1")
        server.redirect("/corp$path", server.url("elsewhere", host = "localhost") + "a/b/maven-metadata.xml")
        assertEquals(Answer.Unknown, ask())
        assertEquals(listOf("/corp$path"), server.paths)
    }

    fun `test a private repository may redirect on its own host`() {
        server.publish("elsewhere", "a:b", "1")
        server.redirect("/corp$path", "/elsewhere$path")
        assertEquals(Answer.Found(setOf("1")), ask())
    }

    fun `test the plugin portal may send us on to Maven Central`() {
        PublicRepositories.central = server.url("central", host = "localhost")
        server.publish("central", "a:b", "1")
        server.redirect("/portal$path", PublicRepositories.central + "a/b/maven-metadata.xml", status = 303)
        assertEquals(Answer.Found(setOf("1")), ask(PublicRepositories.pluginPortal))
    }

    fun `test a public repository can't send us just anywhere`() {
        server.redirect("/central$path", server.url("corp", host = "localhost"))
        assertEquals(Answer.Unknown, ask(PublicRepositories.central))
        assertSize(1, server.paths)
    }

    fun `test a redirect to a local file isn't read`() {
        val file = Files.createTempFile("metadata", ".xml")
        Files.writeString(file, "<metadata><versioning><versions><version>6.6.6</version></versions></versioning></metadata>")
        for (address in listOf(file.toUri().toString(), "file://127.0.0.1$file", "jar:${file.toUri()}!/x", "::")) {
            client.forget()
            server.redirect("/corp$path", address)
            assertEquals(address, Answer.Unknown, ask())
        }
    }

    fun `test a redirect loop ends`() {
        server.redirect("/corp$path", "/corp$path")
        assertEquals(Answer.Unknown, ask())
        assertSize(6, server.paths)
    }

    // Slow, big and strange answers.

    fun `test a server that drips is cut off`() {
        client.deadline = Duration.ofMillis(300)
        var chunks = 0
        server.special["/corp$path"] = { exchange ->
            exchange.sendResponseHeaders(200, 0)
            // Ends when the client hangs up. The limit only keeps a broken client from hanging the test.
            while (chunks++ < 2_000) {
                exchange.responseBody.write(' '.code)
                exchange.responseBody.flush()
                Thread.sleep(10)
            }
        }
        assertEquals(Answer.Unknown, ask())
        assertTrue("$chunks", chunks < 1_000)
    }

    fun `test a server that drips its headers is cut off`() {
        client.deadline = Duration.ofMillis(300)
        var sent = 0
        ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { socket ->
            val dripping = thread {
                // Until the test closes the socket, for as many times as the client comes back.
                runCatching {
                    while (true) socket.accept().use { connection ->
                        runCatching {
                            val out = connection.getOutputStream()
                            out.write("HTTP/1.1 200 OK\r\nX: ".toByteArray())
                            while (sent++ < 2_000) {
                                out.write('a'.code)
                                out.flush()
                                Thread.sleep(10)
                            }
                        }
                    }
                }
            }
            assertEquals(Answer.Unknown, ask("http://127.0.0.1:${socket.localPort}/"))
            socket.close()
            dripping.join()
        }
        assertTrue("$sent", sent < 1_000)
    }

    private fun serve(body: String) {
        client.forget()
        Files.deleteIfExists(client.folder)
        server.special["/corp$path"] = { exchange ->
            exchange.sendResponseHeaders(200, 0)
            exchange.responseBody.write(body.toByteArray())
        }
    }

    fun `test an answer that is too big is dropped`() {
        serve("<metadata>" + " ".repeat(3 * 1024 * 1024) + "</metadata>")
        assertEquals(Answer.Unknown, ask())
    }

    fun `test an answer that isn't XML is no answer`() {
        for (body in listOf("", "<html><body>Sign in", "{}", "<a>".repeat(20_000))) {
            serve(body)
            assertEquals(body.take(20), Answer.Unknown, ask())
        }
    }

    fun `test entities are never expanded`() {
        val secret = Files.createTempFile("secret", ".txt")
        Files.writeString(secret, "TOPSECRET")
        for (declaration in listOf("<!ENTITY x SYSTEM \"${secret.toUri()}\">", "<!ENTITY x SYSTEM \"${server.url("dtd")}\">", "<!ENTITY x \"aaa\">")) {
            serve("<!DOCTYPE m [$declaration]><metadata><versioning><versions><version>&x;</version></versions></versioning></metadata>")
            val answer = ask().toString()
            assertFalse(answer, "SECRET" in answer || "aaa" in answer)
        }
        assertEquals(setOf("/corp$path"), server.paths.toSet())
    }

    fun `test only the list of versions counts`() {
        serve("<metadata><version>9</version><versioning><latest>8</latest><versions><version> 1 </version><version/><x><version>7</version></x></versions></versioning></metadata>")
        assertEquals(Answer.Found(setOf("1")), ask())
    }

    // The cache.

    fun `test answers are cached on disk until they expire`() {
        server.publish("corp", "a:b", "1.0")
        ask()
        client.forget()
        assertEquals(Answer.Found(setOf("1.0")), ask())
        assertSize(1, server.requests)

        server.publish("corp", "a:b", "1.0", "1.1")
        hoursPass(13)
        assertEquals(Answer.Found(setOf("1.0", "1.1")), ask())

        server.fail("corp", 503)
        hoursPass(13)
        assertEquals("an outage doesn't lose what was known", Answer.Found(setOf("1.0", "1.1")), ask())
        assertEquals("nor does going offline", Answer.Found(setOf("1.0", "1.1")), ask(online = false))
        assertSize(3, server.requests)
    }

    fun `test old files and the first version's cache are removed`() {
        val folder = Files.createDirectories(client.folder)
        val old = Files.writeString(folder.resolve("old.txt"), "1")
        val recent = Files.writeString(folder.resolve("recent.txt"), "1")
        Files.setLastModifiedTime(old, FileTime.fromMillis(client.clock() - Duration.ofDays(31).toMillis()))
        Files.setLastModifiedTime(recent, FileTime.fromMillis(client.clock() - Duration.ofDays(29).toMillis()))
        val first = Files.createDirectories(folder.resolveSibling(MavenClient.OLD_FOLDER))
        Files.writeString(first.resolve("x.txt"), "http://me:s3cret@corp.example/")
        ask(online = false)
        assertFalse(Files.exists(old))
        assertTrue(Files.exists(recent))
        assertFalse(Files.exists(first))
    }
}
