package nz.adjmunro.toolbelt.catalogs

import com.intellij.openapi.ide.CopyPasteManager
import java.awt.datatransfer.DataFlavor
import nz.adjmunro.toolbelt.core.ToolbeltSettings

class CopyDeclarationTest : CatalogTestCase() {
    private val catalog = """
        [versions]
        v = "1.0"
        [libraries]
        my-lib_one = { module = "a:one", version.ref = "v" }
        two = { group = "a", name = "two" }
        some-bom = "a:some-bom:2.0"
        [plugins]
        the-plugin = { id = "p.id", version.ref = "v" }
        [bundles]
        both = ["my-lib-one", "two"]
        """

    private fun caretAt(text: String) =
        myFixture.editor.caretModel.moveToOffset(myFixture.editor.document.text.indexOf(text) + 1)

    private fun clipboard() = CopyPasteManager.getInstance().getContents<String>(DataFlavor.stringFlavor)

    private val expected = mapOf(
        "my-lib_one =" to ("implementation(libs.my.lib.one)" to "a:one:1.0"),
        "a:one" to ("implementation(libs.my.lib.one)" to "a:one:1.0"),
        "two =" to ("implementation(libs.two)" to "a:two"),
        "some-bom =" to ("implementation(platform(libs.some.bom))" to "a:some-bom:2.0"),
        "the-plugin" to ("alias(libs.plugins.the.plugin)" to "id(\"p.id\") version \"1.0\""),
        "both" to ("implementation(libs.bundles.both)" to "a:one:1.0\na:two"),
    )

    fun `test the actions copy a declaration or coordinates`() {
        openCatalog(catalog)
        for ((place, copied) in expected) {
            caretAt(place)
            myFixture.performEditorAction("nz.adjmunro.toolbelt.catalogs.copyDeclaration")
            assertEquals(place, copied.first, clipboard())
            myFixture.performEditorAction("nz.adjmunro.toolbelt.catalogs.copyCoordinates")
            assertEquals(place, copied.second, clipboard())
        }
    }

    fun `test the intentions copy the same`() {
        openCatalog(catalog)
        for ((place, copied) in expected) {
            caretAt(place)
            myFixture.launchAction(myFixture.findSingleIntention("Copy ${copied.first}"))
            assertEquals(place, copied.first, clipboard())
            val raw = myFixture.availableIntentions.single { it.familyName == "Copy dependency coordinates" }
            myFixture.launchAction(raw)
            assertEquals(place, copied.second, clipboard())
        }
    }

    fun `test uses the name that the synced project gives the catalogue`() {
        openCatalog(catalog)
        val file = myFixture.file.virtualFile
        val root = file.parent.parent
        fun copied(): String? {
            myFixture.performEditorAction("nz.adjmunro.toolbelt.catalogs.copyDeclaration")
            return clipboard()
        }
        caretAt("my-lib_one =")
        FakeSync.catalogs(project, mapOf(root to mapOf("other" to myFixture.addFileToProject("gradle/other.versions.toml", "").virtualFile)))
        assertEquals("the sync doesn't know the file", "implementation(libs.my.lib.one)", copied())
        FakeSync.catalogs(project, mapOf(root to mapOf("deps" to file)))
        assertEquals("implementation(deps.my.lib.one)", copied())
        assertNotNull(myFixture.findSingleIntention("Copy implementation(deps.my.lib.one)"))
        caretAt("the-plugin")
        assertEquals("alias(deps.plugins.the.plugin)", copied())
        FakeSync.catalogs(project, mapOf(root to mapOf("deps" to file, "libs" to file)))
        assertEquals("both names work, so the usual one", "alias(libs.plugins.the.plugin)", copied())
    }

    fun `test the build that a catalogue belongs to names it, not another one that uses it too`() {
        myFixture.addFileToProject("settings.gradle.kts", "")
        openCatalog(catalog)
        val file = myFixture.file.virtualFile
        val root = file.parent.parent
        val other = myFixture.addFileToProject("build-logic/settings.gradle.kts", "").virtualFile.parent
        caretAt("two =")
        FakeSync.catalogs(project, mapOf(other to mapOf("shared" to file), root to mapOf("deps" to file)))
        assertNotNull(myFixture.findSingleIntention("Copy implementation(deps.two)"))
        FakeSync.catalogs(project, mapOf(other to mapOf("shared" to file), root to emptyMap()))
        assertNotNull(myFixture.findSingleIntention("Copy implementation(shared.two)"))
    }

    private fun offered() = myFixture.availableIntentions.count { it.familyName.startsWith("Copy dependency") }

    fun `test offered on nothing else, and not when off`() {
        openCatalog(catalog)
        caretAt("v = ")
        assertEquals(0, offered())
        caretAt("two =")
        assertEquals(2, offered())
        settings.change { it.copy(copyDeclaration = false) }
        assertEquals(0, offered())
        settings.change { it.copy(copyDeclaration = true) }
        ToolbeltSettings.getInstance().setEnabled("catalogs", false)
        assertEquals(0, offered())
        ToolbeltSettings.getInstance().setEnabled("catalogs", true)
        assertEquals(2, offered())
    }
}
