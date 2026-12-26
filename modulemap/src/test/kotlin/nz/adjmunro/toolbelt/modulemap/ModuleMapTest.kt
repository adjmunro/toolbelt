package nz.adjmunro.toolbelt.modulemap

import nz.adjmunro.toolbelt.gradlemodel.testing.SyncedModule

/** Which modules and arrows are on the map. */
class ModuleMapTest : ModuleMapTestCase() {
    private fun ModuleMap.labels(shown: ShownMap): List<String> = shown.modules.map { modules[it].label }

    private fun labels(withTests: Boolean = false, around: String? = null): List<String> =
        read().run { labels(shown(withTests, around?.let { label -> modules.indexOfFirst { it.label == label } })) }

    fun `test a folder that is only a module because of those in it is left out, and so is the root`() {
        write("settings.gradle.kts", "rootProject.name = \"shop\"\ninclude(\":app\", \":feature:login\", \":tools\", \":empty\")")
        write("build.gradle.kts")
        for (dir in listOf("app", "feature/login", "tools")) write("$dir/build.gradle.kts")
        write("empty/readme.txt")
        assertEquals(listOf(":app", ":empty", ":feature:login", ":tools"), labels())
    }

    fun `test the root is there by its name if something connects to it`() {
        write("settings.gradle.kts", "rootProject.name = \"shop\"\ninclude(\":app\", \":lib\")")
        write("build.gradle.kts", script(":app"))
        write("app/build.gradle.kts")
        write("lib/build.gradle.kts")
        assertEquals(listOf("shop", ":app", ":lib"), labels())

        save("build.gradle.kts", script(tests = listOf(":app")))
        assertEquals(listOf(":app", ":lib"), labels())
        assertEquals("last, so that it moves nothing", listOf(":app", ":lib", "shop"), labels(withTests = true))
    }

    fun `test modules of included builds have the path the main build uses`() {
        write("settings.gradle.kts", "includeBuild(\"build-logic\")\nincludeBuild(\"single\")\ninclude(\":app\")")
        write("app/build.gradle.kts")
        write("build-logic/settings.gradle.kts", "include(\":convention\", \":shared\")")
        write("build-logic/convention/build.gradle.kts", script(":shared"))
        write("build-logic/shared/build.gradle.kts")
        write("single/build.gradle.kts")
        write("buildSrc/build.gradle.kts")
        assertEquals(listOf(":app", ":build-logic:convention", ":build-logic:shared", ":buildSrc", ":single"), labels())
    }

    fun `test two linked projects with a module of the same name`() {
        for (name in listOf("one", "two")) {
            write("$name/settings.gradle.kts", "include(\":app\", \":lib\")")
            write("$name/app/build.gradle.kts", script(":lib"))
            write("$name/lib/build.gradle.kts")
        }
        link("$rootPath/one", "$rootPath/two")
        val map = read()
        assertEquals(listOf("one:app", "one:lib", "two:app", "two:lib"), map.labels(map.shown(false)))
        assertEquals(listOf("one:app" to "one:lib", "two:app" to "two:lib"), map.arrows.map { map.modules[it.from].label to map.modules[it.to].label })
        assertEquals("what Gradle calls it", ":app", map.modules.first { it.label == "two:app" }.path)
    }

    fun `test only what is connected, near and far, but not through someone else's tests`() {
        write("settings.gradle.kts", "include(${(listOf("app", "feature", "core", "base", "fakes", "other", "demo", "alone")).joinToString { "\":$it\"" }})")
        write("app/build.gradle.kts", script(":feature"))
        write("feature/build.gradle.kts", script(":core"))
        write("core/build.gradle.kts", script(":base", tests = listOf(":fakes")))
        write("base/build.gradle.kts")
        // A test-only circle, through which everything would be connected to everything.
        write("fakes/build.gradle.kts", script(":core", ":other"))
        write("other/build.gradle.kts")
        write("demo/build.gradle.kts", script(":other", tests = listOf(":core")))
        write("alone/build.gradle.kts")

        assertEquals(setOf(":app", ":feature", ":core", ":base", ":fakes"), labels(around = ":core").toSet())
        assertEquals(setOf(":app", ":feature", ":core", ":base", ":fakes", ":other", ":demo"), labels(withTests = true, around = ":core").toSet())
        assertEquals("what the tests of :core need is nothing to :feature", setOf(":app", ":feature", ":core", ":base"), labels(withTests = true, around = ":feature").toSet())
        assertEquals(listOf(":alone"), labels(around = ":alone"))
    }

    fun `test groups have different colours, which stay when another comes`() {
        fun modules(vararg paths: String) = paths.map { MapModule(it, it, it, it.trim(':').substringBefore(':'), null, "", false) }
        val some = modules(":app", ":core:a", ":core:b", ":feature:a", ":feature:b", ":data:a", ":data:b")
        val tints = tints(some)
        assertEquals(setOf("app", "core", "feature", "data"), tints.keys)
        assertEquals("all different", tints.size, tints.values.toSet().size)
        assertEquals("only those that share a name go without", setOf("core", "data"), tints(some, colours = 2).keys)

        val more = tints(some + modules(":zebra:a", ":zebra:b"))
        assertEquals(tints.filterKeys { it != "app" }, more.filterKeys { it != "app" && it != "zebra" })
    }

    fun `test tests decide nothing about where the boxes are`() {
        write("settings.gradle.kts", "include(\":app\", \":core\", \":fakes\", \":lone\")")
        write("app/build.gradle.kts", script(":core", tests = listOf(":fakes")))
        write("core/build.gradle.kts", script(tests = listOf(":fakes", ":lone")))
        write("fakes/build.gradle.kts", script(":core"))
        write("lone/build.gradle.kts")
        val map = read()
        fun drawn(withTests: Boolean) = draw(map, MapDrawing.EMPTY.options.copy(withTests = withTests))
        val (without, with) = drawn(false) to drawn(true)
        assertEquals(without.modules.map { it.module.key to it.box }, with.modules.map { it.module.key to it.box })
        assertEquals(2, without.arrows.size)
        assertEquals(5, with.arrows.size)
    }

    fun `test what only the sync knows`() {
        write("settings.gradle.kts", "include(\":app\", \":core\")")
        write("app/build.gradle.kts")
        write("core/build.gradle.kts")
        sync(SyncedModule(":", ""), synced(":app", ":core"), synced(":core"))
        assertFalse(read().arrows.single().isDeclared)
        save("app/build.gradle.kts", script(":core"))
        assertTrue(read().arrows.single().isDeclared)
    }
}
