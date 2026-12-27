package nz.adjmunro.toolbelt.catalogs

import com.intellij.psi.PsiFile
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.searches.ReferencesSearch
import nz.adjmunro.toolbelt.core.ToolbeltSettings
import org.toml.lang.psi.TomlFile
import org.toml.lang.psi.TomlKeySegment

/** What Toolbelt adds to the usages that the IDE finds. */
class ScriptUsagesTest : CatalogTestCase() {
    private lateinit var catalog: PsiFile

    private fun script(text: String, name: String = "app/build.gradle.kts") = myFixture.addFileToProject(name, text.trimIndent())

    override fun setUp() {
        super.setUp()
        catalog = catalog(
            """
            [versions]
            min-sdk_level = "26"
            okio = "3.9.0"
            [libraries]
            okio = { module = "com.squareup.okio:okio", version.ref = "okio" }
            okio-fake = "com.squareup.okio:okio-fakefilesystem:3.9.0"
            [plugins]
            okio = "a.plugin:1"
            """,
        )
    }

    private fun key(accessor: String): TomlKeySegment = Catalog.of(catalog as TomlFile).find(accessor)!!.key

    /** The lines that Toolbelt adds to Find Usages, with what it points at in square brackets. */
    private fun usages(accessor: String): List<String> =
        ReferencesSearch.search(key(accessor), GlobalSearchScope.projectScope(project)).findAll()
            .filter { it.javaClass.name.startsWith("nz.adjmunro.") }
            .map { reference ->
                val text = reference.element.containingFile.text
                val range = reference.absoluteRange
                text.substring(0, range.startOffset).substringAfterLast('\n') + "[" + range.substring(text) + "]" +
                    text.substring(range.endOffset).substringBefore('\n')
            }
            .sorted()

    fun `test finds versions and accessors with something after them`() {
        script("val sdk = libs.versions.min.sdk.level.get().toInt()\nval other = min.sdk.level", "a/build.gradle.kts")
        script("val sdk = provider { libs.versions.min.sdk.level }", "b/build.gradle.kts")
        script("val found = libs.versions.min.sdk.level.orNull", "c/build.gradle.kts")
        assertEquals(
            listOf(
                "val found = libs.versions.min.sdk.[level].orNull",
                "val sdk = libs.versions.min.sdk.[level].get().toInt()",
                "val sdk = provider { libs.versions.min.sdk.[level] }",
            ),
            usages("versions.min.sdk.level"),
        )
        script("val module = libs.okio.get().module\nval fake = libs.okio.fake.get()", "d/build.gradle.kts")
        assertEquals(listOf("val module = libs.[okio].get().module"), usages("okio"))
        assertEquals(listOf("val fake = libs.okio.[fake].get()"), usages("okio.fake"))
    }

    fun `test finds accessors that aren't an argument by themselves`() {
        script("val okio = libs.okio\nval later = provider { libs.okio }\ndependencies {\n  api(libs.okio.get())\n  api(platform(libs.okio)) // the IDE has this one\n}")
        assertEquals(listOf("  api(libs.[okio].get())", "val later = provider { libs.[okio] }", "val okio = libs.[okio]"), usages("okio"))
    }

    fun `test finds a version that is a whole argument`() {
        script("println(libs.versions.okio)")
        assertEquals(listOf("println(libs.versions.[okio])"), usages("versions.okio"))
    }

    fun `test tells entries with the same name apart, and catalogues`() {
        myFixture.addFileToProject("gradle/other.versions.toml", "[versions]\nokio = \"1\"")
        script("val a = other.versions.okio.get()\nval b = libs.plugins.okio.get()\nval c = okio.versions.okio")
        assertEquals(emptyList<String>(), usages("versions.okio"))
        assertEquals(emptyList<String>(), usages("okio"))
        assertEquals(1, usages("plugins.okio").size)
    }

    fun `test only in build scripts, and not when off`() {
        script("val a = libs.versions.okio.get()", "app/Other.kt")
        assertEquals(emptyList<String>(), usages("versions.okio"))
        script("val a = libs.versions.okio.get()")
        assertEquals(1, usages("versions.okio").size)
        ToolbeltSettings.getInstance().setEnabled("catalogs", false)
        assertEquals(emptyList<String>(), usages("versions.okio"))
        ToolbeltSettings.getInstance().setEnabled("catalogs", true)
        assertEquals(1, usages("versions.okio").size)
    }

    fun `test a new name for a version reaches the scripts`() {
        val script = script("val sdk = libs.versions.min.sdk.level.get().toInt()\nval okio = libs.versions.okio")
        myFixture.renameElement(key("versions.min.sdk.level"), "lowest-sdk")
        assertEquals("val sdk = libs.versions.lowest.sdk.get().toInt()\nval okio = libs.versions.okio", script.text)
        assertTrue(catalog.text.contains("lowest-sdk = \"26\""))
        myFixture.renameElement(key("versions.okio"), "okio-all")
        assertTrue(script.text.endsWith("val okio = libs.versions.okio.all"))
        assertTrue(catalog.text, catalog.text.contains("version.ref = \"okio-all\""))
    }
    fun `test a new name that Kotlin keeps for itself gets backticks`() {
        val script = script("val a = libs.versions.okio.get()\nval b = libs.versions.min.sdk.level")
        myFixture.renameElement(key("versions.okio"), "play-object")
        assertEquals("val a = libs.versions.play.`object`.get()\nval b = libs.versions.min.sdk.level", script.text)
        myFixture.renameElement(key("versions.play.object"), "in-2x")
        assertEquals("val a = libs.versions.`in`.`2x`.get()\nval b = libs.versions.min.sdk.level", script.text)
    }
}
