package dev.toolbelt.catalogs

import com.intellij.codeInsight.daemon.GutterMark
import com.intellij.codeInsight.daemon.GutterIconNavigationHandler
import com.intellij.codeInsight.daemon.LineMarkerInfo
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.util.io.FileUtil
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.TestActionEvent
import dev.toolbelt.core.ToolbeltSettings
import org.jetbrains.plugins.gradle.settings.GradleSettings
import org.toml.lang.psi.TomlFile
import java.awt.datatransfer.DataFlavor
import java.awt.event.MouseEvent
import java.util.concurrent.CountDownLatch
import javax.swing.JPanel

class UpdateGutterTest : NetworkTestCase() {
    /** Line number to tooltip of our icons. */
    private fun icons(): Map<Int, String> = myFixture.findAllGutters()
        .filter { it.tooltipText?.startsWith("Version ") == true }
        .associate { lineOf(it) to it.tooltipText!! }

    private fun lineOf(mark: GutterMark): Int {
        val highlighter = (mark as LineMarkerInfo.LineMarkerGutterIconRenderer<*>).lineMarkerInfo
        return myFixture.editor.document.getLineNumber(highlighter.startOffset) + 1
    }

    /** The popup's items for the entry with this alias. */
    private fun popup(alias: String): List<AnAction> {
        val file = myFixture.file as TomlFile
        val entry = Catalog.of(file).entries.first { it.alias == alias }
        return UpdateActions.group(file, Update.find(file, entry)!!).getChildren(null).filter { it !is Separator }
    }

    private fun texts(actions: List<AnAction>) = actions.map { it.templatePresentation.text }

    private fun perform(actions: List<AnAction>, text: String) {
        val action = actions.single { it.templatePresentation.text == text }
        action.actionPerformed(TestActionEvent.createTestEvent(action))
    }

    fun `test marks a version with a newer release, inline or shared`() {
        server.publish("central", "com.squareup.okio:okio", "3.0.0", "3.9.0", "4.0.0-alpha1")
        server.publish("central", "a:inline", "1.0", "1.1")
        server.publish("central", "a:current", "2.0")
        server.publish("portal", "p.id:p.id.gradle.plugin", "0.1", "0.2")
        openCatalog(
            """
            [versions]
            okio = "3.0.0"
            [libraries]
            okio = { module = "com.squareup.okio:okio", version.ref = "okio" }
            inline = "a:inline:1.0"
            current = "a:current:2.0"
            bom-managed = { module = "a:managed" }
            [plugins]
            p = { id = "p.id", version = "0.1" }
            """,
        )
        lookUp()
        assertEquals(
            mapOf(
                2 to "Version 3.9.0 is available, 3.0.0 is declared",
                5 to "Version 1.1 is available, 1.0 is declared",
                9 to "Version 0.2 is available, 0.1 is declared",
            ),
            icons(),
        )
        assertTrue("nothing asks about a version nobody declared", server.paths.none { "managed" in it })
    }

    fun `test a shared version waits for every library that uses it`() {
        server.publish("central", "a:one", "1.0", "1.1", "1.2")
        server.publish("central", "a:two", "1.0", "1.1")
        val text = """
            [versions]
            shared-version = "1.0"
            [libraries]
            one = { module = "a:one", version.ref = "shared-version" }
            two = { module = "a:two", version.ref = "shared.version" }
            """
        openCatalog(text)
        lookUp()
        assertEquals(mapOf(2 to "Version 1.1 is available, 1.0 is declared"), icons())

        server.fail("central", 500)
        MavenClient.getInstance().folder = createTemp()
        restart()
        lookUp()
        assertEquals("one library is unknown, so nothing is offered", emptyMap<Int, String>(), icons())
    }

    private fun createTemp() = FileUtil.createTempDirectory("metadata", null).toPath()

    fun `test pre-releases follow the setting`() {
        server.publish("central", "a:b", "1.0", "2.0-beta1")
        openCatalog("[libraries]\nb = \"a:b:1.0\"")
        lookUp()
        assertEmpty(icons().entries)

        settings.change { it.copy(preReleases = true) }
        lookUp()
        assertEquals(mapOf(2 to "Version 2.0-beta1 is available, 1.0 is declared"), icons())
    }

    fun `test one click sets the version and one undo puts it back`() {
        server.publish("central", "a:b", "1.0", "1.1")
        val before = "[versions]\nv = { strictly = \"1.0\" }\n[libraries]\nb = { module = \"a:b\", version.ref = \"v\" }\nc = \"a:b:1.0\""
        openCatalog(before)
        lookUp()

        perform(popup("v"), "Set to 1.1")
        assertEquals(before.replace("strictly = \"1.0\"", "strictly = \"1.1\""), myFixture.editor.document.text)
        myFixture.performEditorAction("\$Undo")
        assertEquals(before, myFixture.editor.document.text)

        perform(popup("c"), "Set to 1.1")
        assertEquals(before.replace("a:b:1.0", "a:b:1.1"), myFixture.editor.document.text)
        lookUp()
        assertEquals("only the shared one is still old", setOf(2), icons().keys)
    }

    fun `test the popup offers versions, notes and declarations`() {
        server.publish("central", "a:b", "1.0-rc1", "1.0", "1.1-rc1")
        openCatalog("[versions]\nv = \"1.0-rc1\"\n[libraries]\nmy_lib-b = { module = \"a:b\", version.ref = \"v\" }")
        lookUp()
        val popup = popup("v")
        assertEquals(
            listOf(
                "Set to 1.0", "Set to 1.1-rc1", "Release Notes for 1.0", "Release Notes for 1.1-rc1", "Copy implementation(libs.my.lib.b)",
            ),
            texts(popup),
        )
        perform(popup, "Copy implementation(libs.my.lib.b)")
        assertEquals("implementation(libs.my.lib.b)", CopyPasteManager.getInstance().getContents<String>(DataFlavor.stringFlavor))
    }

    fun `test ranges are left alone`() {
        server.publish("central", "a:b", "1.0", "1.1", "2.0")
        openCatalog("[libraries]\na = \"a:b:[1.0,2.0[\"\nb = { module = \"a:b\", version = { strictly = \"[1.0,1.1[\", prefer = \"1.0\" } }\nc = \"a:b:1.+\"")
        lookUp()
        assertEmpty(icons().entries)
    }

    fun `test offers nothing where setting one part would contradict another`() {
        server.publish("central", "a:b", "1.0", "2.0")
        val versions = listOf(
            "{ strictly = \"1.0\", prefer = \"1.0\" }", "\"1.0!!1.0\"", "{ strictly = \"1.0\", require = \"1.0\" }",
            "{ require = \"1.0\", reject = [\"1.5\"] }", "\"\\u0031.0\"", "{ strictly = \"1.0\" }", "\"1.0!!\"",
        )
        openCatalog("[versions]\n" + versions.withIndex().joinToString("\n") { (i, it) -> "v$i = $it" } +
            "\n[libraries]\n" + versions.indices.joinToString("\n") { "l$it = { module = \"a:b\", version.ref = \"v$it\" }" })
        lookUp()
        assertEquals("only the last two have a single part", setOf(7, 8), icons().keys)
        perform(popup("v6"), "Set to 2.0")
        assertTrue("v6 = \"2.0!!\"" in myFixture.editor.document.text)
    }

    fun `test Kotlin isn't raised away from the KSP made for it`() {
        server.publish("portal", "k:k.gradle.plugin", "2.1.0", "2.2.0")
        server.publish("portal", "ksp:ksp.gradle.plugin", "2.1.0-1.0.28", "2.1.0-1.0.29", "2.2.0-2.0.2")
        val kotlin = "[versions]\nkotlin = \"2.1.0\"\n[plugins]\nk = { id = \"k\", version.ref = \"kotlin\" }\n"
        openCatalog(kotlin + "ksp = \"ksp:2.1.0-1.0.28\"")
        lookUp()
        assertEquals(mapOf(5 to "Version 2.1.0-1.0.29 is available, 2.1.0-1.0.28 is declared"), icons())
        WriteCommandAction.runWriteCommandAction(project) { myFixture.editor.document.setText(kotlin) }
        lookUp()
        assertEquals(setOf(2), icons().keys)
    }

    fun `test a private group never reaches a public repository`() {
        myFixture.addFileToProject(
            "settings.gradle.kts",
            """
            dependencyResolutionManagement {
                repositories {
                    mavenCentral()
                    maven("${server.url("corp")}") { content { includeGroup("com.corp") } }
                }
            }
            """,
        )
        server.publish("corp", "com.corp:lib", "1.0", "1.1")
        server.publish("central", "a:b", "1.0")
        openCatalog("[libraries]\nlib = \"com.corp:lib:1.0\"\nlost = \"com.corp:lost:1.0\"\nb = \"a:b:1.0\"")
        lookUp()
        assertEquals(mapOf(2 to "Version 1.1 is available, 1.0 is declared"), icons())
        assertEquals(
            setOf("/corp/com/corp/lib/maven-metadata.xml", "/corp/com/corp/lost/maven-metadata.xml", "/central/a/b/maven-metadata.xml"),
            server.paths.toSet(),
        )
    }

    fun `test a private repository that wants a login keeps the name from outsiders and gets no credentials`() {
        // Only the corporate repository is declared, so asking anyone else would be this plugin's own idea.
        myFixture.addFileToProject("settings.gradle", "dependencyResolutionManagement { repositories { maven { url '${server.url("corp")}' } } }")
        server.fail("corp", 401)
        openCatalog("[libraries]\nlib = \"com.corp:lib:1.0\"")
        val before = java.net.Authenticator.getDefault()
        var asked = false
        java.net.Authenticator.setDefault(object : java.net.Authenticator() {
            override fun getPasswordAuthentication(): java.net.PasswordAuthentication {
                asked = true
                return java.net.PasswordAuthentication("me", "secret".toCharArray())
            }
        })
        try {
            lookUp()
        } finally {
            java.net.Authenticator.setDefault(before)
        }
        assertEquals(setOf("/corp/com/corp/lib/maven-metadata.xml"), server.paths.toSet())
        assertFalse(asked)
        assertTrue(server.requests.none { request -> request.headers.keys.any { it.equals("Authorization", ignoreCase = true) } })
    }

    fun `test once the private repository says no the public ones are asked`() {
        myFixture.addFileToProject("settings.gradle", "dependencyResolutionManagement { repositories { maven { url '${server.url("corp")}' } } }")
        server.publish("central", "a:b", "1.0", "1.1")
        openCatalog("[libraries]\nb = \"a:b:1.0\"")
        lookUp()
        assertEquals(listOf("/corp/a/b/maven-metadata.xml", "/central/a/b/maven-metadata.xml"), server.paths)
        assertEquals(setOf(2), icons().keys)
    }

    fun `test requests say nothing about the user`() {
        server.publish("central", "a:b", "1.0")
        openCatalog("[libraries]\nb = \"a:b:1.0\"")
        lookUp()
        val headers = server.requests.first().headers.mapKeys { it.key.lowercase() }
        assertEquals(listOf("Toolbelt"), headers["user-agent"])
        assertEquals(emptySet<String>(), headers.keys - setOf("user-agent", "accept", "accept-encoding", "host", "connection", "cache-control", "pragma"))
    }

    fun `test answers are cached on disk until they expire`() {
        server.publish("central", "a:b", "1.0", "1.1")
        openCatalog("[libraries]\nb = \"a:b:1.0\"")
        lookUp()
        assertEquals(1, server.requests.size)

        restart()
        lookUp()
        assertEquals("the disk cache answers", 1, server.requests.size)
        assertEquals(setOf(2), icons().keys)

        server.publish("central", "a:b", "1.0", "1.1", "1.2")
        hoursPass(13)
        lookUp()
        assertEquals(2, server.requests.size)
        assertEquals(mapOf(2 to "Version 1.2 is available, 1.0 is declared"), icons())

        server.fail("central", 503)
        hoursPass(13)
        lookUp()
        assertEquals("an outage doesn't lose what was known", mapOf(2 to "Version 1.2 is available, 1.0 is declared"), icons())
    }

    fun `test no requests with the network off, Gradle offline or the feature off`() {
        server.publish("central", "a:b", "1.0", "1.1")
        openCatalog("[libraries]\nb = \"a:b:1.0\"")

        settings.change { it.copy(network = false) }
        lookUp()
        VersionLookup.getInstance(project).reset()
        settings.change { it.copy(network = true) }
        GradleSettings.getInstance(project).isOfflineWork = true
        lookUp()
        VersionLookup.getInstance(project).reset()
        GradleSettings.getInstance(project).isOfflineWork = false
        settings.change { it.copy(updates = false) }
        lookUp()
        settings.change { it.copy(updates = true) }
        ToolbeltSettings.getInstance().setEnabled("catalogs", false)
        lookUp()
        assertEmpty(server.paths)
        assertEmpty(icons().entries)

        ToolbeltSettings.getInstance().setEnabled("catalogs", true)
        lookUp()
        assertEquals(setOf(2), icons().keys)
    }

    fun `test switching the network on takes effect in an open catalogue`() {
        server.publish("central", "a:b", "1.0", "1.1")
        settings.change { it.copy(network = false) }
        openCatalog("[libraries]\nb = \"a:b:1.0\"")
        lookUp()
        assertEmpty(icons().entries)

        settings.change { it.copy(network = true) }
        lookUp()
        assertEquals(setOf(2), icons().keys)
    }

    fun `test only a catalogue open in an editor is looked up`() {
        server.publish("central", "a:b", "1.0", "1.1")
        openCatalog("[libraries]\nb = \"a:b:1.0\"")
        val file = myFixture.file as TomlFile
        FileEditorManager.getInstance(project).closeFile(file.virtualFile)

        VersionLookup.getInstance(project).refresh(file)

        assertFalse(VersionLookup.getInstance(project).isBusy)
        assertEmpty(server.paths)
    }

    fun `test a big catalogue sends four requests at a time, and none after the network goes off`() {
        val names = (1..12).map { "lib$it" }
        names.forEach { server.publish("central", "a:$it", "1.0", "1.1") }
        val gate = CountDownLatch(1)
        server.gate = gate
        openCatalog("[libraries]\n" + names.joinToString("\n") { "$it = \"a:$it:1.0\"" })
        val lookup = VersionLookup.getInstance(project)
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

    fun `test an icon from before an edit still opens the right popup, or none`() {
        server.publish("central", "a:b", "1.0", "1.1")
        openCatalog("[libraries]\nb = \"a:b:1.0\"")
        lookUp()
        val marker = (myFixture.findAllGutters().single { it.tooltipText?.startsWith("Version ") == true }
            as LineMarkerInfo.LineMarkerGutterIconRenderer<*>).lineMarkerInfo
        myFixture.editor.document.let { document ->
            WriteCommandAction.runWriteCommandAction(project) { document.setText(document.text.replace("1.0", "1.1")) }
        }
        PsiDocumentManager.getInstance(project).commitAllDocuments()
        val event = MouseEvent(JPanel(), MouseEvent.MOUSE_CLICKED, 0, 0, 0, 0, 1, false)
        // Would throw on dead PSI, or for want of a screen if it did try to open a popup.
        marker.element?.let { element ->
            @Suppress("UNCHECKED_CAST")
            (marker.navigationHandler as GutterIconNavigationHandler<PsiElement>).navigate(event, element)
        }
    }
}
