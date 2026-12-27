package nz.adjmunro.toolbelt.catalogs

import com.intellij.codeInsight.hints.declarative.PsiPointerInlayActionPayload
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.psi.util.parentOfType
import nz.adjmunro.toolbelt.core.ToolbeltSettings
import org.toml.lang.psi.TomlKeyValue

class ScriptHintsTest : CatalogTestCase() {
    private fun addCatalog() = catalog(
        """
        [versions]
        okhttp = "5.1.0"
        kotlin_lang = "2.4.0"
        rich = { strictly = "[1.7, 1.8[", prefer = "1.7.25" }

        [libraries]
        okhttp = { module = "com.squareup.okhttp3:okhttp", version.ref = "okhttp" }
        okhttp-logging_interceptor = { module = "com.squareup.okhttp3:logging-interceptor", version.ref = "okhttp" }
        shorthand = "com.google.code.gson:gson:2.11.0"
        split = { group = "org.slf4j", name = "slf4j-api", version.ref = "rich" }
        inline-rich = { module = "a:b", version = { require = "1.0", reject = ["1.1"] } }
        compose-ui = { module = "androidx.compose.ui:ui" }
        broken = { module = "a:broken", version.ref = "gone" }
        camelCase-Upper = "a:camel:1"
        dotted.module = "a:dotted"
        dotted.version.ref = "kotlin-lang"

        [libraries.subtable]
        module = "a:subtable"
        version = "3"

        [plugins]
        kotlin-jvm = { id = "org.jetbrains.kotlin.jvm", version.ref = "kotlin-lang" }
        short = "com.example.short:0.1"

        [bundles]
        net = ["okhttp", "okhttp.logging.interceptor", "missing"]
        """,
    )

    /** The hint for one accessor in a Kotlin script, checked to sit right after it. */
    private fun kotlin(accessor: String): Hint? = hintAfter(accessor, "dependencies { implementation($accessor) }", "a/build.gradle.kts")

    private fun groovy(accessor: String): Hint? = hintAfter(accessor, "dependencies { implementation $accessor }", "b/build.gradle")

    private fun hintAfter(accessor: String, script: String, path: String): Hint? {
        openScript(script, path)
        val hint = hints().also { assertTrue("$it", it.size <= 1) }.singleOrNull()
        if (hint != null) assertEquals(accessor, script.indexOf(accessor) + accessor.length, hint.offset)
        WriteCommandAction.runWriteCommandAction(project) { myFixture.file.delete() }
        return hint
    }

    fun `test shows what the catalogue declares, in both script languages`() {
        addCatalog()
        val expected = mapOf(
            "libs.okhttp" to "com.squareup.okhttp3:okhttp:5.1.0",
            "libs.okhttp.logging.interceptor" to "com.squareup.okhttp3:logging-interceptor:5.1.0",
            "libs.shorthand" to "com.google.code.gson:gson:2.11.0",
            "libs.split" to "org.slf4j:slf4j-api:{strictly [1.7, 1.8[; prefer 1.7.25}",
            "libs.inline.rich" to "a:b:{require 1.0; reject 1.1}",
            "libs.compose.ui" to "androidx.compose.ui:ui",
            "libs.camelCase.upper" to "a:camel:1",
            "libs.dotted" to "a:dotted:2.4.0",
            "libs.subtable" to "a:subtable:3",
            "libs.plugins.kotlin.jvm" to "org.jetbrains.kotlin.jvm:2.4.0",
            "libs.plugins.short" to "com.example.short:0.1",
            "libs.bundles.net" to "3 libraries",
            "libs.versions.okhttp.get()" to "5.1.0",
            "libs.versions.kotlin.lang" to "2.4.0",
            "libs.versions.okhttp.orNull" to "5.1.0",
            "libs.shorthand.isPresent" to "com.google.code.gson:gson:2.11.0",
            "libs.okhttp.asProvider()" to "com.squareup.okhttp3:okhttp:5.1.0",
        )
        for ((accessor, text) in expected) {
            assertEquals("Kotlin $accessor", text, kotlin(accessor)?.text)
            assertEquals("Groovy $accessor", text, groovy(accessor)?.text)
        }
    }

    fun `test shows nothing for anything else`() {
        addCatalog()
        for (accessor in listOf("libs.okhttp.logging", "libs.nope", "other.okhttp", "a.libs.okhttp")) {
            assertNull("Kotlin $accessor", kotlin(accessor))
            assertNull("Groovy $accessor", groovy(accessor))
        }
    }

    fun `test a call on the value leaves the hint on the accessor`() {
        addCatalog()
        openScript("val jvm = libs.versions.okhttp.get().toInt()\nval id = libs.plugins.short.get().pluginId")
        val script = myFixture.editor.document.text
        assertEquals(
            listOf(script.indexOf(".toInt") to "5.1.0", script.indexOf(".pluginId") to "com.example.short:0.1"),
            hints().map { it.offset to it.text },
        )
    }

    fun `test several accessors on a line get a hint each`() {
        addCatalog()
        openScript("val both = listOf(libs.okhttp, libs.shorthand)")
        assertEquals(listOf("com.squareup.okhttp3:okhttp:5.1.0", "com.google.code.gson:gson:2.11.0"), hints().map { it.text })
    }

    fun `test the tooltip lists a bundle and explains a missing version`() {
        addCatalog()
        assertEquals(
            "<html>com.squareup.okhttp3:okhttp:5.1.0<br>com.squareup.okhttp3:logging-interceptor:5.1.0<br>missing (not in the catalogue)</html>",
            kotlin("libs.bundles.net")?.tooltip,
        )
        assertTrue(kotlin("libs.compose.ui")!!.tooltip!!.contains("BOM"))
        assertTrue(kotlin("libs.broken")!!.tooltip!!.contains("gone"))
    }

    fun `test clicking goes to the entry in the catalogue`() {
        addCatalog()
        openScript("dependencies { implementation(libs.okhttp.logging.interceptor) }")
        val target = (hints().single().action!!.payload as PsiPointerInlayActionPayload).pointer.element!!
        assertEquals("libs.versions.toml", target.containingFile.name)
        assertEquals("okhttp-logging_interceptor", target.parentOfType<TomlKeyValue>()!!.key.text)
    }

    fun `test a script in an included build uses the catalogues of that build`() {
        val own = catalog("[libraries]\na = \"g:main:1\"").virtualFile
        val root = own.parent.parent
        val included = myFixture.addFileToProject("pier/planks/all.versions.toml", "[libraries]\na = \"g:pier:1\"").virtualFile
        FakeSync.catalogs(project, mapOf(root to mapOf("libs" to own, "deps" to own), included.parent.parent to mapOf("libs" to included)))
        val script = "dependencies { implementation(libs.a); implementation(deps.a) }"
        openScript(script, "app/build.gradle.kts")
        assertEquals(listOf("g:main:1", "g:main:1"), hints().map { it.text })
        openScript(script, "pier/deck/build.gradle.kts")
        assertEquals(listOf("g:pier:1"), hints().map { it.text })
    }

    fun `test a script outside the folder of every build can use any of them`() {
        val file = myFixture.addFileToProject("main/planks/all.versions.toml", "[libraries]\na = \"g:a:1\"").virtualFile
        FakeSync.catalogs(project, mapOf(file.parent.parent to mapOf("deps" to file)))
        openScript("dependencies { implementation(deps.a) }", "elsewhere/build.gradle.kts")
        assertEquals(listOf("g:a:1"), hints().map { it.text })
    }

    fun `test follows an edit to the catalogue`() {
        val catalog = catalog("[libraries]\na = \"g:a:1\"")
        openScript("dependencies { implementation(libs.a) }")
        assertEquals("g:a:1", hints().single().text)

        WriteCommandAction.runWriteCommandAction(project) { catalog.fileDocument.setText("[libraries]\na = \"g:a:2\"") }
        com.intellij.psi.PsiDocumentManager.getInstance(project).commitAllDocuments()

        assertEquals("g:a:2", hints().single().text)
    }

    fun `test only build scripts get hints`() {
        addCatalog()
        openScript("val a = libs.okhttp", "a/Other.kt")
        assertEmpty(hints())
    }

    fun `test switching off and on again`() {
        addCatalog()
        assertNotNull(kotlin("libs.okhttp"))
        settings.change { it.copy(scriptHints = false) }
        assertNull(kotlin("libs.okhttp"))
        assertNull(groovy("libs.okhttp"))
        settings.change { it.copy(scriptHints = true) }
        assertNotNull(kotlin("libs.okhttp"))

        ToolbeltSettings.getInstance().setEnabled("catalogs", false)
        assertNull(kotlin("libs.okhttp"))
        ToolbeltSettings.getInstance().setEnabled("catalogs", true)
        assertNotNull(kotlin("libs.okhttp"))
    }
}
