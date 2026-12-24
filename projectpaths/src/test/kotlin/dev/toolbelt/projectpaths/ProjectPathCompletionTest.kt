package dev.toolbelt.projectpaths

import com.intellij.codeInsight.lookup.LookupManager
import dev.toolbelt.core.ToolbeltSettings

class ProjectPathCompletionTest : GradleProjectTestCase() {
    private val all = listOf(":app", ":core", ":feature", ":feature:login")

    private fun closeLookup() = LookupManager.getInstance(project).hideActiveLookup()

    // The test IDE has the Android plugin, which offers Maven coordinates here without the feature.
    fun `test only project paths are offered inside project()`() {
        sync()
        open("app/build.gradle.kts", """dependencies { implementation(project(":<caret>")) }""")

        assertSameElements(complete(), all)
    }

    fun `test the settings script is used before a sync`() {
        open("app/build.gradle.kts", """dependencies { implementation(project(":<caret>")) }""")

        assertSameElements(complete(), all)
    }

    fun `test a module included since the last sync is offered`() {
        sync()
        write("fresh/build.gradle.kts")
        open("settings.gradle.kts", """include(":app", ":core", ":feature:login", ":fresh")""")
        open("app/build.gradle.kts", """dependencies { implementation(project(":<caret>")) }""")

        assertSameElements(complete(), all + ":fresh")
    }

    fun `test a sync adds the modules the settings script computes`() {
        open("app/build.gradle.kts", """dependencies { implementation(project(":<caret>")) }""")
        assertSameElements(complete(), all)
        closeLookup()

        sync(*DEFAULT_MODULES, SyncedModule(":generated", "generated"))

        assertSameElements(complete(), all + ":generated")
    }

    fun `test any segment matches and replaces the whole string`() {
        sync()
        open("app/build.gradle.kts", """dependencies { implementation(project(":log<caret>")) }""")

        complete()

        assertEquals("""dependencies { implementation(project(":feature:login")) }""", text)
    }

    fun `test a segment matches without the leading colon`() {
        open("app/build.gradle.kts", """project("logi<caret>")""")

        complete()

        assertEquals("""project(":feature:login")""", text)
    }

    fun `test abbreviated segments match`() {
        open("app/build.gradle.kts", """project(":fea:lo<caret>")""")

        complete()

        assertEquals("""project(":feature:login")""", text)
    }

    fun `test completing part-way through a path replaces the rest of it`() {
        open("app/build.gradle.kts", """dependencies { implementation(project(":co<caret>ature:login")) }""")

        choose(":core")

        assertEquals("""dependencies { implementation(project(":core")) }""", text)
    }

    fun `test Groovy scripts complete too`() {
        sync()
        open("core/build.gradle", """dependencies { implementation project(':<caret>') }""")
        assertSameElements(complete(), all)

        open("core/build.gradle", """dependencies { implementation project(':log<caret>:x') }""")
        choose(":feature:login")
        assertEquals("""dependencies { implementation project(':feature:login') }""", text)
    }

    fun `test named arguments and other calls that take a path`() {
        for (call in listOf(
            "project(path = \":<caret>\", configuration = \"x\")",
            "project(mapOf(\"path\" to \":<caret>\"))",
            "evaluationDependsOn(\":<caret>\")",
            "rootProject.findProject(\":<caret>\")",
        )) {
            open("app/build.gradle.kts", call)
            assertSameElements("$call: ", complete(), all)
            closeLookup()
        }
        for (call in listOf(
            "project(path: ':<caret>', configuration: 'x')",
            "implementation project(path: ':<caret>')",
            "findProject(':<caret>')",
        )) {
            open("core/build.gradle", call)
            assertSameElements("$call: ", complete(), all)
            closeLookup()
        }
    }

    fun `test other strings are left alone`() {
        for ((file, call) in listOf(
            "app/build.gradle.kts" to "project(\":app\", configuration = \":<caret>\")",
            "app/build.gradle.kts" to "other.project(\":<caret>\")",
            "app/build.gradle.kts" to "include(\":<caret>\")",
            "core/build.gradle" to "project(path: ':app', configuration: ':<caret>')",
            "app/Helpers.kt" to "fun f() = project(\":<caret>\")",
            "scripts/tool.main.kts" to "project(\":<caret>\")",
        )) {
            open(file, call)
            assertDoesntContain(complete(), ":feature:login")
            closeLookup()
        }
    }

    fun `test an included build offers its own projects`() {
        sync()
        open("build-logic/convention/build.gradle.kts", """dependencies { implementation(project(":<caret>")) }""")

        complete()

        assertEquals("""dependencies { implementation(project(":convention")) }""", text)
    }

    fun `test a convention plugin offers the main build's projects`() {
        sync()
        open("build-logic/convention/src/main/kotlin/android.gradle.kts", """project(":<caret>")""")

        assertSameElements(complete(), all)
    }

    fun `test include offers module directories that are not included yet`() {
        write("tools/lint/build.gradle.kts")
        write("app/build/generated/build.gradle")
        open(
            "settings.gradle.kts",
            """
            pluginManagement { includeBuild("build-logic") }
            include(":app", ":core", ":feature:login")
            include(":<caret>")
            """,
        )

        complete()

        // `:feature` exists as the parent of `:feature:login`, but no line names it.
        assertSameElements(fixture.lookupElementStrings!!, ":feature", ":tools:lint")
    }

    fun `test include completes in a Groovy settings script`() {
        write("groovy/settings.gradle")
        write("groovy/lib/build.gradle")
        open("groovy/settings.gradle", """include ':li<caret>'""")

        complete()

        assertEquals("""include ':lib'""", text)
    }

    fun `test switching the feature off removes the paths, and on brings them back`() {
        open("app/build.gradle.kts", """project(":<caret>")""")
        ToolbeltSettings.getInstance().setEnabled(ProjectPathsFeature.id, false)
        assertDoesntContain(complete(), ":feature:login")
        closeLookup()

        ToolbeltSettings.getInstance().setEnabled(ProjectPathsFeature.id, true)

        assertSameElements(complete(), all)
    }
}
