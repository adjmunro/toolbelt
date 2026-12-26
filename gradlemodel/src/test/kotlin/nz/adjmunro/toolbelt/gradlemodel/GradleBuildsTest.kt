package nz.adjmunro.toolbelt.gradlemodel

import com.intellij.openapi.application.readAction
import nz.adjmunro.toolbelt.gradlemodel.testing.LinkedGradleTestCase
import nz.adjmunro.toolbelt.gradlemodel.testing.SyncedModule

/** Which builds and modules there are, from the settings scripts, from a sync, and from both when they disagree. */
class GradleBuildsTest : LinkedGradleTestCase() {
    private fun builds(): List<GradleBuild> = inBackground { readAction { gradleBuilds(project) } }

    private fun paths(): List<String> = builds().flatMap { it.modules }.map { it.path } - ":"

    private fun scriptOf(path: String): String? = builds().flatMap { it.modules }.first { it.path == path }.script?.path?.removePrefix("$rootPath/")

    fun `test two builds can have a module with the same path, and the identity path tells them apart`() {
        write("settings.gradle.kts", "rootProject.name = \"shop\"\nincludeBuild(\"tools/logic\")\ninclude(\":app\")")
        write("app/build.gradle.kts")
        write("tools/logic/settings.gradle.kts", "rootProject.name = \"conventions\"\ninclude(\":app\")")
        write("tools/logic/app/build.gradle.kts")
        write("tools/logic/buildSrc/build.gradle.kts")
        fun identities() = builds().map { build -> build.identityPath to build.modules.map { it.identityPath } }
        val expected = listOf(
            ":" to listOf(":", ":app"),
            ":logic" to listOf(":logic", ":logic:app"),
            ":logic:buildSrc" to listOf(":logic:buildSrc"),
        )
        assertEquals(expected, identities())
        assertEquals(listOf("shop", "conventions", "buildSrc"), builds().map { it.name })
        assertEquals(listOf(true, false, false), builds().map { it.isMain })

        sync(
            SyncedModule(":", ""), SyncedModule(":app", "app"),
            SyncedModule(":", "tools/logic", identity = ":logic"), SyncedModule(":app", "tools/logic/app", identity = ":logic:app"),
            SyncedModule(":", "tools/logic/buildSrc", identity = ":logic:buildSrc"),
        )
        assertEquals(expected, identities())
    }

    fun `test each linked project comes with the builds it includes`() {
        write("one/settings.gradle", "includeBuild 'logic'")
        write("one/logic/build.gradle")
        write("two/settings.gradle", "includeBuild '../one'")
        link("$rootPath/two", "$rootPath/one")
        assertEquals(listOf("one" to "one", "logic" to "one", "two" to "two"), builds().map { it.root.name to it.main.name })
    }

    fun `test a failed sync keeps what the last good one said`() {
        write("settings.gradle.kts", "plugins { id(\"com.example.modules\") }\nnames.forEach { include(it) }")
        write("plugin/build.gradle.kts")
        write("samples/build.gradle.kts")
        sync(SyncedModule(":", ""), SyncedModule(":plugin", "plugin"))
        assertEquals(listOf(":plugin"), paths())
        assertFalse(syncedBuilds(project).single().isStale)

        syncAndFail()
        assertEquals(listOf(":plugin"), paths())
        assertTrue(syncedBuilds(project).single().isStale)

        save("settings.gradle.kts", "plugins { id(\"com.example.modules\") }\nnames.forEach { include(it) }\ninclude(\":samples\")")
        assertEquals(listOf(":plugin", ":samples"), paths())
    }

    fun `test a first sync that fails leaves the guesses in place`() {
        write("settings.gradle.kts", "names.forEach { include(it) }")
        write("app/build.gradle.kts")
        syncAndFail()
        assertEquals(listOf(":app"), paths())
    }

    fun `test Gradle takes the Groovy script if there are both`() {
        write("settings.gradle", "include ':groovy'")
        write("settings.gradle.kts", "include(\":kotlin\")")
        for (name in listOf("build.gradle", "build.gradle.kts", "groovy/build.gradle", "groovy/build.gradle.kts", "kotlin/build.gradle.kts")) write(name)
        assertEquals(listOf(":groovy"), paths())
        assertEquals("settings.gradle", builds().single().settings?.name)
        assertEquals("build.gradle", scriptOf(":"))
        assertEquals("groovy/build.gradle", scriptOf(":groovy"))
    }

    fun `test a project opened through a symlink is one build, under the path that was opened`() {
        fixture.addFileToProject("shared/build.gradle.kts", "")
        write("settings.gradle.kts", "includeBuild(\"logic\")\nincludeBuild(\"../shared\")\ninclude(\":app\")")
        write("app/build.gradle.kts")
        write("logic/build.gradle.kts")
        val opened = symlink("opened")
        link(opened)
        val before = builds()
        assertEquals(listOf(opened, "$opened/logic"), before.map { it.root.path }.filter { it.startsWith(opened) })
        assertEquals(3, before.size)

        // Gradle reports the real folders.
        sync(
            SyncedModule(":", ""), SyncedModule(":app", "app"), SyncedModule(":", "logic", identity = ":logic"),
            SyncedModule(":", "../shared", identity = ":shared"), linked = opened,
        )
        assertEquals(before.map { build -> build.root to build.modules.map { it.script } }, builds().map { build -> build.root to build.modules.map { it.script } })

        // The same project linked twice is still one.
        link(opened, rootPath)
        assertEquals(3, builds().size)
    }

    fun `test a module that the script renames has one entry once it is synced`() {
        write("settings.gradle.kts", "include(\":b\")\nproject(\":b\").name = \"renamed\"")
        write("b/build.gradle.kts")
        assertEquals(listOf(":b"), paths())
        sync(SyncedModule(":", ""), SyncedModule(":renamed", "b"))
        assertEquals(listOf(":renamed"), paths())
    }

    fun `test a module included under another name since the sync takes over its folder`() {
        write("settings.gradle.kts", "include(\":old\")\nproject(\":old\").projectDir = file(\"code\")")
        write("code/build.gradle.kts")
        sync(SyncedModule(":", ""), SyncedModule(":old", "code"))
        save("settings.gradle.kts", "include(\":new\")\nproject(\":new\").projectDir = file(\"code\")")
        assertEquals(listOf(":new"), paths())
    }

    fun `test an edit to the settings script after a sync brings back no guesses`() {
        val script = "File(\"libs\").listFiles().forEach { include(\":libs:\" + it.name) }"
        write("settings.gradle.kts", script)
        write("libs/one/build.gradle.kts")
        write("samples/build.gradle")
        assertEquals(listOf(":libs:one", ":samples"), paths())
        sync(SyncedModule(":", ""), SyncedModule(":libs", "libs"), SyncedModule(":libs:one", "libs/one"))
        save("settings.gradle.kts", "$script\n// A comment")
        assertEquals(listOf(":libs", ":libs:one"), paths())
        syncAndFail()
        assertEquals(listOf(":libs", ":libs:one"), paths())
    }

    fun `test a module removed before anyone asked about the synced ones`() {
        write("settings.gradle.kts", "includeBuild(\"logic\")\ninclude(\":one\", \":two\")")
        for (dir in listOf("one", "two", "logic")) write("$dir/build.gradle.kts")
        sync(SyncedModule(":", ""), SyncedModule(":one", "one"), SyncedModule(":two", "two"), SyncedModule(":", "logic", identity = ":logic"))
        save("settings.gradle.kts", "include(\":one\")")
        assertEquals(listOf(":one"), paths())
        assertEquals(listOf(rootPath), builds().map { it.root.path })
    }

    fun `test a script named after its folder only counts if the settings script works names out`() {
        write("settings.gradle.kts", "include(\":odd\", \":moved\")\nproject(\":moved\").projectDir = file(\"elsewhere\")")
        write("odd/odd.gradle.kts")
        write("elsewhere/elsewhere.gradle.kts")
        write("elsewhere/other.gradle.kts")
        assertNull(scriptOf(":odd"))

        save("settings.gradle.kts", "include(\":odd\", \":moved\")\nproject(\":moved\").projectDir = file(\"elsewhere\")\nchildren.forEach { it.buildFileName = nameFor(it) }")
        assertEquals("odd/odd.gradle.kts", scriptOf(":odd"))
        assertEquals("elsewhere/elsewhere.gradle.kts", scriptOf(":moved"))
    }

    fun `test a build script that the settings script names and that isn't there`() {
        write("settings.gradle.kts", "include(\":a\")\nproject(\":a\").buildFileName = \"a.gradle.kts\"")
        write("a/build.gradle.kts")
        assertNull(scriptOf(":a"))
    }
}
