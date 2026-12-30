package nz.adjmunro.toolbelt.catalogs

import com.intellij.codeInsight.daemon.GutterMark
import com.intellij.codeInsight.daemon.LineMarkerInfo
import com.intellij.codeInsight.daemon.LineMarkerProvider
import com.intellij.codeInsight.daemon.LineMarkerProviders
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.lang.LanguageExtensionPoint
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.extensions.LoadingOrder
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.progress.ProgressManager
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.testFramework.TestActionEvent
import org.toml.lang.TomlLanguage
import org.toml.lang.psi.TomlFile
import java.awt.datatransfer.DataFlavor
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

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

    fun `test pre-releases follow the setting`() {
        server.publish("central", "a:b", "1.0", "2.0-beta1")
        openCatalog("[libraries]\nb = \"a:b:1.0\"")
        lookUp()
        assertEmpty(icons().entries)

        settings.change { it.copy(preReleases = true) }
        lookUp()
        assertEquals(mapOf(2 to "Version 2.0-beta1 is available, 1.0 is declared"), icons())
    }

    fun `test an answer that comes while the gutter icons are being collected still shows`() {
        server.publish("central", "a:b", "1.0", "1.1")
        val gate = CountDownLatch(1)
        server.gate = gate
        // The IDE asks for what is in sight and then for the rest, and this one last. After that it no longer checks whether to stop.
        var calls = 0
        val last = object : LineMarkerProvider {
            override fun getLineMarkerInfo(element: PsiElement): LineMarkerInfo<*>? = null

            override fun collectSlowLineMarkers(elements: List<PsiElement>, result: MutableCollection<in LineMarkerInfo<*>>) {
                if (++calls != 2) return
                gate.countDown()
                val indicator = ProgressManager.getInstance().progressIndicator
                val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
                while (!indicator.isCanceled && System.nanoTime() < end) Thread.onSpinWait()
                assertTrue("the answer restarts the highlighting", indicator.isCanceled)
            }
        }
        val extension = LanguageExtensionPoint<LineMarkerProvider>("", last).apply { pluginDescriptor = PluginManagerCore.getPlugin(PluginManagerCore.CORE_ID)!! }
        LineMarkerProviders.EP_NAME.point.registerExtension(extension, LoadingOrder.LAST, testRootDisposable)
        assertSame("or this tests nothing", last, LineMarkerProviders.getInstance().allForLanguageOrAny(TomlLanguage).last())
        openCatalog("[libraries]\nb = \"a:b:1.0\"")
        lookUp()
        assertTrue("the answer came while the icons were being collected", calls >= 2)
        assertEquals(setOf(2), icons().keys)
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

    private val shared = """
        [versions]
        shared-version = "1.0"
        [libraries]
        one = { module = "a:one", version.ref = "shared-version" }
        two = { module = "a:two", version.ref = "shared.version" }
        """

    fun `test a shared version is raised to what every library has`() {
        server.publish("central", "a:one", "1.0", "1.1", "1.2")
        server.publish("central", "a:two", "1.0", "1.1")
        openCatalog(shared)
        lookUp()
        assertEquals(mapOf(2 to "Version 1.1 is available, 1.0 is declared"), icons())
    }

    fun `test a shared version is left alone while one library is unknown`() {
        server.publish("central", "a:one", "1.0", "1.1")
        server.special[server.metadataPath("central", "a:two")] = { it.sendResponseHeaders(500, -1) }
        openCatalog(shared)
        lookUp()
        assertTrue(server.metadataPath("central", "a:one") in server.paths)
        assertEquals(emptyMap<Int, String>(), icons())
    }

    fun `test a click on an icon from before an edit opens no popup`() {
        server.publish("central", "a:b", "1.0", "1.1")
        openCatalog("[libraries]\nb = \"a:b:1.0\"")
        lookUp()
        val file = myFixture.file as TomlFile
        val key = Catalog.of(file).libraries.single().key.firstChild
        assertNotNull(UpdateActions.at(file, key))
        val document = myFixture.editor.document
        WriteCommandAction.runWriteCommandAction(project) { document.setText(document.text.replace("1.0", "1.1")) }
        PsiDocumentManager.getInstance(project).commitAllDocuments()
        assertNull("the version is up to date now", UpdateActions.at(file, key))
    }
}
