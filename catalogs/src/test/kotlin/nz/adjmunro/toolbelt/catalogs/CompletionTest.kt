package nz.adjmunro.toolbelt.catalogs

import com.intellij.testFramework.PlatformTestUtil
import java.nio.file.Files
import nz.adjmunro.toolbelt.core.ToolbeltSettings

class CompletionTest : NetworkTestCase() {
    private val head = """
        [versions]
        kotlin = "2.4.0"
        "multi.part" = "1.0"
        [libraries]
        okhttp = { module = "com.squareup.okhttp3:okhttp", version.ref = "kotlin" }
        "dotted.name" = "a:dotted:1.0"
        [plugins]
        used = "p.used:1.0"

    """.trimIndent()

    override fun setUp() {
        super.setUp()
        val cache = GradleHome.folder!!.resolve("caches/modules-2/files-2.1")
        for (folder in listOf(
            "com.squareup.okio/okio/3.9.0", "com.squareup.okio/okio/3.10.0", "com.squareup.okio/okio/4.0.0-alpha1",
            "com.google.gson/gson/2.11.0", "p.cached/p.cached.gradle.plugin/0.9", "p.cached/p.cached.gradle.plugin/0.10",
        )) {
            Files.createDirectories(cache.resolve(folder).resolve("abc123"))
        }
        LocalArtifacts.getInstance().apply {
            forget()
            val job = refresh(project)!!
            PlatformTestUtil.waitWithEventsDispatching("Gradle's cache was never read", { job.isCompleted }, 30)
        }
    }

    /** Every suggestion at the caret, one string per row in the popup. */
    private fun complete(text: String): List<String> {
        myFixture.configureByText("libs.versions.toml", head + text.trimIndent())
        val items = myFixture.completeBasic() ?: return listOf(myFixture.editor.document.text.removePrefix(head))
        return items.map { it.lookupString }
    }

    fun `test coordinates come from the Gradle cache and the catalogue`() {
        val modules = complete("[libraries]\nz = { module = \"<caret>\" }")
        assertContainsElements(modules, "com.squareup.okio:okio", "com.google.gson:gson", "com.squareup.okhttp3:okhttp")
        assertTrue("$modules", modules.none { it.startsWith("p.cached:") })
        assertContainsElements(complete("[libraries]\nz = { group = \"<caret>\" }"), "com.squareup.okio", "com.google.gson")
        assertEquals("gson", complete("[libraries]\nz = { group = \"com.google.gson\", name = \"<caret>\" }").first())
    }

    fun `test the shorthand completes to the newest stable version`() {
        // The IDE adds Google's own with that name, as soon as it has loaded its list of them.
        val (googles, others) = complete("[libraries]\nz = \"okio<caret>\"").partition { it.startsWith("androidx.") }
        assertEquals("besides $googles", listOf("com.squareup.okio:okio:3.10.0"), others)
        myFixture.lookup.currentItem = myFixture.lookupElements!!.single { it.lookupString == others.single() }
        myFixture.finishLookup('\n')
        myFixture.checkResult(head + "[libraries]\nz = \"com.squareup.okio:okio:3.10.0\"")
    }

    fun `test versions are listed newest first`() {
        assertEquals(
            listOf("4.0.0-alpha1", "3.10.0", "3.9.0"),
            complete("[libraries]\nz = { module = \"com.squareup.okio:okio\", version = \"<caret>\" }").take(3),
        )
        assertEquals(
            listOf("0.10", "0.9"),
            complete("[plugins]\nz = { id = \"p.cached\", version = \"<caret>\" }").take(2),
        )
    }

    fun `test a shared version offers what all its users have`() {
        myFixture.configureByText(
            "libs.versions.toml",
            "[versions]\nokio = \"<caret>\"\n[libraries]\na = { module = \"com.squareup.okio:okio\", version.ref = \"okio\" }",
        )
        assertEquals(listOf("4.0.0-alpha1", "3.10.0", "3.9.0"), myFixture.completeBasic().map { it.lookupString })
    }

    fun `test plugin ids`() {
        assertContainsElements(complete("[plugins]\nz = { id = \"<caret>\" }"), "p.cached", "p.used")
    }

    fun `test published versions are offered once they are known`() {
        server.publish("central", "a:dotted", "1.0", "1.5")
        openCatalog("[libraries]\ndotted = \"a:dotted:1.0\"")
        lookUp()
        assertContainsElements(complete("[libraries]\nz = { module = \"a:dotted\", version = \"<caret>\" }"), "1.5", "1.0")
    }

    fun `test the IDE's suggestions are there once`() {
        // The IDE offers most of these itself, and ours come from the same file.
        val cases = mapOf(
            "[libraries]\nz = { module = \"a:b\", version.ref = \"<caret>\" }" to listOf("kotlin", "multi.part"),
            "[plugins]\nz = { id = \"a\", version = { ref = \"<caret>\" } }" to listOf("kotlin", "multi.part"),
            "[bundles]\nz = [\"<caret>\"]" to listOf("dotted.name", "okhttp"),
            "[libraries]\nz = { <caret> }" to listOf("group", "module", "name", "version"),
            "[plugins]\nz = { <caret> }" to listOf("id", "version"),
        )
        for ((text, expected) in cases) assertEquals(text, expected, complete(text).sorted())
    }

    fun `test the IDE completes the one table left`() {
        assertEquals(listOf("bundles"), complete("[libraries]\n[versions]\n[plugins]\n[<caret>]"))
    }

    fun `test a bundle doesn't offer what it has`() {
        assertEquals(
            listOf("[bundles]\nz = [\"okhttp\", \"dotted.name\"]"),
            complete("[bundles]\nz = [\"okhttp\", \"dot<caret>\"]"),
        )
    }

    fun `test accepting replaces the rest of the string`() {
        assertEquals(
            listOf("[plugins]\nz = { id = \"p.cached\", version = \"1\" }"),
            complete("[plugins]\nz = { id = \"p.ca<caret>.old.id\", version = \"1\" }"),
        )
    }

    fun `test other TOML files are left alone`() {
        myFixture.configureByText("Cargo.toml", "[plugins]\nz = { id = \"<caret>\" }")
        assertEmpty(myFixture.completeBasic())
    }

    fun `test switching off and on again`() {
        val text = "[plugins]\nz = { id = \"<caret>\" }"
        settings.change { it.copy(completion = false) }
        assertEmpty(complete(text))
        settings.change { it.copy(completion = true) }
        assertNotEmpty(complete(text))
        ToolbeltSettings.getInstance().setEnabled("catalogs", false)
        assertEmpty(complete(text))
        ToolbeltSettings.getInstance().setEnabled("catalogs", true)
        assertNotEmpty(complete(text))
    }
}
