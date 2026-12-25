package nz.adjmunro.toolbelt.catalogs

import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.externalSystem.model.project.repository.ProjectRepositoryData
import com.intellij.openapi.externalSystem.model.project.repository.UrlRepositoryData
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.PlatformTestUtil
import nz.adjmunro.toolbelt.core.ToolbeltSettings
import kotlinx.coroutines.runBlocking
import org.jetbrains.plugins.gradle.settings.GradleSettings
import org.toml.lang.psi.TomlFile
import org.toml.lang.psi.TomlFileType
import java.net.Authenticator
import java.net.PasswordAuthentication
import java.nio.file.Files
import java.util.concurrent.CountDownLatch

/** Who gets asked about what, seen from the server's side. */
class LookupTest : NetworkTestCase() {
    private val lookup get() = VersionLookup.getInstance(project)

    private fun metadata(repository: String, coordinate: String) = server.metadataPath(repository, coordinate)

    /** What `com.corp:lib` leads to with these repositories in the settings script. */
    private fun requestsFor(repositories: String): List<String> {
        declare(repositories)
        openCatalog("[libraries]\nlib = \"com.corp:lib:1.0\"")
        lookUp()
        return server.paths
    }

    private fun corp(rest: String = "") = "maven(\"${server.url("corp")}\") $rest"

    private val library = "[libraries]\nlib = \"com.corp:lib:1.0\""

    private fun versions(coordinate: String) = coordinate.split(":").let { (group, name) -> lookup.versions(Coordinate(group, name)) }

    // Which repositories.

    fun `test only declared repositories are asked, in their order`() {
        server.publish("google", "com.corp:lib", "1.0")
        assertEquals(listOf(metadata("central", "com.corp:lib"), metadata("google", "com.corp:lib")), requestsFor("mavenCentral(); google()"))
    }

    fun `test the search ends at the first repository that has it`() {
        server.publish("central", "com.corp:lib", "1.0", "1.1")
        assertEquals(listOf(metadata("central", "com.corp:lib")), requestsFor("mavenCentral(); google()"))
        assertEquals(setOf("1.0", "1.1"), versions("com.corp:lib"))
    }

    fun `test the search ends at a public repository that doesn't answer`() {
        server.fail("central", 500)
        assertEquals(listOf(metadata("central", "com.corp:lib")), requestsFor("mavenCentral(); google()"))
    }

    private fun assertEndsAtPrivate(status: Int) {
        server.fail("corp", status)
        assertEquals(listOf(metadata("corp", "com.corp:lib")), requestsFor(corp() + "; mavenCentral()"))
    }

    fun `test the search ends at a private repository that says 404`() = assertEndsAtPrivate(404)
    fun `test the search ends at a private repository that wants a login`() = assertEndsAtPrivate(401)
    fun `test the search ends at a private repository that refuses`() = assertEndsAtPrivate(403)
    fun `test the search ends at a private repository that fails`() = assertEndsAtPrivate(503)

    fun `test the search passes a private repository whose filter is for others`() =
        assertEquals(listOf(metadata("central", "com.corp:lib")), requestsFor(corp("{ content { includeGroup(\"com.other\") } }; mavenCentral()")))

    fun `test the search ends at a repository that can't be read`() =
        assertEquals(listOf(metadata("google", "com.corp:lib")), requestsFor("google(); if (ci) { ${corp()} }; mavenCentral()"))

    fun `test a library in mavenLocal is nobody else's business`() {
        val folder = LocalMaven.home!!.resolve("repository/com/corp/lib/1.0")
        Files.createDirectories(folder)
        assertEmpty(requestsFor("mavenLocal(); mavenCentral()"))
    }

    fun `test a library that isn't in mavenLocal is looked for further on`() =
        assertEquals(listOf(metadata("central", "com.corp:lib")), requestsFor("mavenLocal(); mavenCentral()"))

    fun `test plugins use the portal unless plugin repositories are declared`() {
        val plugin = "[plugins]\np = \"com.corp.p:1.0\"\nown = { id = \"com.corp.own\", version = \"unspecified\" }"
        openCatalog(plugin)
        lookUp()
        assertEquals("not the build's own plugin", listOf(metadata("portal", "com.corp.p:com.corp.p.gradle.plugin")), server.paths)
        server.requests.clear()

        settingsScript("pluginManagement { repositories { ${corp()}; gradlePluginPortal() } }")
        restart()
        lookUp()
        assertEquals(listOf(metadata("corp", "com.corp.p:com.corp.p.gradle.plugin")), server.paths)
    }

    fun `test snapshots aren't looked up`() {
        openCatalog("[libraries]\nlib = \"com.corp:lib:1.0-SNAPSHOT\"")
        lookUp()
        assertEmpty(server.paths)
    }

    // Repositories that can't be known.

    fun `test nothing is sent when a settings plugin may declare repositories`() {
        settingsScript("plugins { id(\"com.corp.conventions\") version \"1\" }")
        openCatalog("$library\n[plugins]\np = \"com.corp.p:1.0\"")
        lookUp()
        assertEmpty(server.paths)
    }

    fun `test nothing is sent when an init script may declare repositories`() {
        val scripts = Files.createDirectories(GradleHome.folder!!.resolve("init.d"))
        Files.writeString(scripts.resolve("corp.gradle"), "allprojects { repositories { maven { url 'https://corp.example' } } }")
        openCatalog("$library\n[plugins]\np = \"com.corp.p:1.0\"")
        lookUp()
        assertEmpty(server.paths)
    }

    fun `test an init script about something else changes nothing`() {
        Files.writeString(GradleHome.folder!!.resolve("init.gradle"), "gradle.taskGraph.whenReady { println('hello') }")
        openCatalog(library)
        lookUp()
        assertNotEmpty(server.paths)
    }

    fun `test nothing is sent for a build without a settings script`() {
        runWriteAction { myFixture.findFileInTempDir("settings.gradle.kts").delete(this) }
        openCatalog(library)
        lookUp()
        assertEmpty(server.paths)
    }

    fun `test nothing is sent for a loose catalogue`() {
        val file = LightVirtualFile("libs.versions.toml", TomlFileType, library)
        myFixture.openFileInEditor(file)
        lookup.refresh(myFixture.file as TomlFile)
        PlatformTestUtil.waitWithEventsDispatching("The lookup never ended", { !lookup.isBusy }, 30)
        assertEmpty(server.paths)
    }

    fun `test a catalogue deeper in the build follows the nearest settings script`() {
        declare("mavenCentral(); exclusiveContent { forRepository { ${corp()} }; filter { includeGroup(\"com.corp\") } }")
        val file = myFixture.addFileToProject("gradle/catalogs/libs.versions.toml", library)
        myFixture.configureFromExistingVirtualFile(file.virtualFile)
        lookUp()
        assertEquals(listOf(metadata("corp", "com.corp:lib")), server.paths)
    }

    // Repositories that build scripts declare. Only a sync tells.

    private fun sync(vararg repositories: ProjectRepositoryData) {
        val root = myFixture.findFileInTempDir("settings.gradle.kts").parent.path
        FakeSync.run(project, root, emptyMap(), repositories = repositories.toList())
        lookup.reset()
        refreshOpenEditors(project)
        lookUp()
    }

    private val central get() = FakeSync.repository(server.url("central"))
    private val google get() = FakeSync.repository(server.url("google"))
    private val private get() = FakeSync.repository(server.url("corp"))

    fun `test where modules may declare their own, nothing is sent before a sync`() {
        settingsScript("dependencyResolutionManagement { repositories { mavenCentral() } }")
        openCatalog(library)
        lookUp()
        assertEmpty(server.paths)
        sync()
        assertEquals("no module does", listOf(metadata("central", "com.corp:lib")), server.paths)
    }

    fun `test public repositories from the model are asked in order`() {
        settingsScript("")
        openCatalog(library)
        sync(google, central)
        assertEquals(listOf(metadata("google", "com.corp:lib"), metadata("central", "com.corp:lib")), server.paths)
    }

    fun `test a private repository in the model, with a filter nobody can see, keeps names from the public ones`() {
        settingsScript("")
        openCatalog(library)
        sync(central, private)
        assertEmpty(server.paths)
    }

    fun `test the root build script supplies the filters the model lacks`() {
        settingsScript("")
        myFixture.addFileToProject(
            "build.gradle.kts", "allprojects { repositories { ${corp("{ content { includeGroup(\"com.corp\") } }")}; mavenCentral() } }",
        )
        openCatalog("$library\nother = \"a:b:1.0\"")
        sync(private, central)
        assertEquals(setOf(metadata("corp", "com.corp:lib"), metadata("central", "a:b")), server.paths.toSet())
    }

    fun `test nothing is sent when a sync shows nothing of what a settings plugin adds`() {
        settingsScript("plugins { id(\"com.corp.conventions\") version \"1\" }")
        openCatalog(library)
        sync(central)
        assertEmpty(server.paths)
    }

    fun `test a private repository that a sync reveals is asked, and nobody else`() {
        settingsScript("plugins { id(\"com.corp.conventions\") version \"1\" }")
        openCatalog(library)
        sync(private, central)
        assertEquals(listOf(metadata("corp", "com.corp:lib")), server.paths)
    }

    fun `test an ivy repository in the model keeps names from the public ones`() {
        settingsScript("")
        openCatalog(library)
        sync(FakeSync.repository(server.url("corp"), UrlRepositoryData.Type.IVY), central)
        assertEmpty(server.paths)
    }

    fun `test a module's own private repository stops the ones in settings`() {
        settingsScript("dependencyResolutionManagement { repositories { mavenCentral() } }")
        openCatalog(library)
        sync(private)
        assertEmpty(server.paths)
    }

    // Trust and secrets.

    fun `test release notes of a private library don't lead to a public site`() {
        declare("${corp()}; mavenCentral()")
        server.publish("corp", "com.corp:lib", "1.0", "1.1")
        openCatalog(library)
        lookUp()
        val file = myFixture.file as TomlFile
        val target = Update.find(file, Catalog.of(file).libraries.single())!!.releaseNotes("1.1")
        assertEquals(server.url("corp") + "com/corp/lib/", runBlocking { ReleaseNotes.getInstance(project).find(target) })
        assertTrue("${server.paths}", server.paths.all { it.startsWith("/corp/") })
    }

    fun `test an untrusted project sends nothing until it is trusted`() {
        declare("mavenCentral()")
        TrustedProjects.setProjectTrusted(project, false)
        server.publish("central", "a:b", "1.0", "1.1")
        openCatalog("[libraries]\nb = \"a:b:1.0\"")
        lookUp()
        val notes = ReleaseNotesTarget(Coordinate("a", "b"), "1.0", server.url("central"), "fallback")
        assertEquals("fallback", runBlocking { ReleaseNotes.getInstance(project).find(notes) })
        assertEmpty(server.paths)

        TrustedProjects.setProjectTrusted(project, true)
        lookUp()
        assertEquals(listOf(metadata("central", "a:b")), server.paths)
    }

    fun `test a password from the synced model goes nowhere`() {
        settingsScript("")
        openCatalog(library)
        server.publish("corp", "com.corp:lib", "1.0", "1.1")
        sync(FakeSync.repository(server.url("corp").replace("http://", "http://me:s3cret@")))
        assertEquals(setOf("1.0", "1.1"), versions("com.corp:lib"))
        assertNoCredentialsSent()
        val cached = Files.list(MavenClient.getInstance().folder).use { files -> files.toList().map { Files.readString(it) } }
        assertSize(1, cached)
        assertFalse(cached.single(), "s3cret" in cached.single() || "http" in cached.single())
    }

    private fun assertNoCredentialsSent() =
        assertTrue(server.requests.none { request -> request.headers.keys.any { it.equals("Authorization", ignoreCase = true) } })

    fun `test a server that asks for a login gets none`() {
        val before = Authenticator.getDefault()
        var asked = false
        Authenticator.setDefault(object : Authenticator() {
            override fun getPasswordAuthentication(): PasswordAuthentication {
                asked = true
                return PasswordAuthentication("me", "secret".toCharArray())
            }
        })
        try {
            server.fail("corp", 401)
            assertSize(1, requestsFor(corp()))
        } finally {
            Authenticator.setDefault(before)
        }
        assertFalse(asked)
        assertNoCredentialsSent()
    }

    fun `test requests say nothing about the user`() {
        openCatalog(library)
        lookUp()
        val headers = server.requests.first().headers.mapKeys { it.key.lowercase() }
        assertEquals(listOf("Toolbelt"), headers["user-agent"])
        assertEquals(emptySet<String>(), headers.keys - setOf("user-agent", "accept", "accept-encoding", "host", "connection", "cache-control", "pragma"))
    }

    // Switches. Each on its own, so that one can't hide another.

    private fun assertSilentWhile(off: () -> Unit, on: () -> Unit) {
        openCatalog(library)
        off()
        lookUp()
        assertEmpty(server.paths)
        on()
        lookup.reset()
        refreshOpenEditors(project)
        lookUp()
        assertNotEmpty(server.paths)
    }

    fun `test no requests with the network off`() =
        assertSilentWhile({ settings.change { it.copy(network = false) } }, { settings.change { it.copy(network = true) } })

    fun `test no requests with updates off`() =
        assertSilentWhile({ settings.change { it.copy(updates = false) } }, { settings.change { it.copy(updates = true) } })

    fun `test no requests with the feature off`() = assertSilentWhile(
        { ToolbeltSettings.getInstance().setEnabled("catalogs", false) }, { ToolbeltSettings.getInstance().setEnabled("catalogs", true) },
    )

    fun `test no requests while Gradle is offline`() = assertSilentWhile(
        { GradleSettings.getInstance(project).isOfflineWork = true }, { GradleSettings.getInstance(project).isOfflineWork = false },
    )

    fun `test only a catalogue open in an editor is looked up`() {
        openCatalog(library)
        val file = myFixture.file as TomlFile
        FileEditorManager.getInstance(project).closeFile(file.virtualFile)
        lookup.refresh(file)
        assertFalse(lookup.isBusy)
        assertEmpty(server.paths)
    }

    // Load.

    fun `test a big catalogue sends four requests at a time, and none after the network goes off`() {
        val names = (1..12).map { "lib$it" }
        val gate = CountDownLatch(1)
        server.gate = gate
        openCatalog("[libraries]\n" + names.joinToString("\n") { "$it = \"a:$it:1.0\"" })
        try {
            lookup.refresh(myFixture.file as TomlFile)
            PlatformTestUtil.waitWithEventsDispatching("Four never came", { server.requests.size >= 4 }, 30)
            // Nothing signals that a fifth stays away, so give it a moment to turn up.
            assertFalse(pollFor(500) { server.requests.size > 4 })
            GradleSettings.getInstance(project).isOfflineWork = true
        } finally {
            gate.countDown()
        }
        PlatformTestUtil.waitWithEventsDispatching("The lookup never ended", { !lookup.isBusy }, 30)
        assertEquals(4, server.requests.size)
    }

    private fun pollFor(millis: Long, condition: () -> Boolean): Boolean {
        val end = System.nanoTime() + millis * 1_000_000
        while (System.nanoTime() < end) {
            if (condition()) return true
            Thread.onSpinWait()
        }
        return false
    }

    fun `test one entry that fails costs the others nothing and isn't tried on every pass`() {
        server.publish("central", "a:good", "1.0", "1.1")
        var attempts = 0
        // Stands in for whatever goes wrong next: an unchecked exception in the middle of one lookup.
        val client = MavenClient.getInstance()
        client.beforeRequest = { address -> if ("bad" in address.path) { attempts++; throw IllegalStateException("broken") } }
        try {
            openCatalog("[libraries]\nbad = \"a:bad:1.0\"\ngood = \"a:good:1.0\"")
            lookUp()
            assertEquals(setOf("1.0", "1.1"), versions("a:good"))
            WriteCommandAction.runWriteCommandAction(project) { myFixture.editor.document.insertString(0, "# edited\n") }
            lookUp()
            assertEquals(1, attempts)
        } finally {
            client.beforeRequest = {}
        }
    }
}
