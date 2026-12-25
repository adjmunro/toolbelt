package nz.adjmunro.toolbelt.projectpaths

import com.intellij.codeInsight.completion.CompletionContributor
import com.intellij.codeInsight.completion.CompletionContributorEP
import com.intellij.codeInsight.completion.CompletionParameters
import com.intellij.codeInsight.completion.CompletionResultSet
import com.intellij.codeInsight.lookup.Lookup
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.codeInsight.lookup.LookupManager
import com.intellij.openapi.extensions.DefaultPluginDescriptor
import com.intellij.openapi.extensions.ExtensionPointName
import nz.adjmunro.toolbelt.core.ToolbeltSettings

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

        choose(":feature:login")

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

    fun `test other strings are left to other contributors`() {
        addOtherContributor()
        for ((file, call) in listOf(
            "app/build.gradle.kts" to "project(\":app\", configuration = \":<caret>\")",
            "app/build.gradle.kts" to "other.project(\":<caret>\")",
            "app/build.gradle.kts" to "include(\":<caret>\")",
            "core/build.gradle" to "project(path: ':app', configuration: ':<caret>')",
            "app/Helpers.kt" to "fun f() = project(\":<caret>\")",
            "scripts/tool.main.kts" to "project(\":<caret>\")",
            "settings.gradle.kts" to "fileTree(rootDir) { include(\"<caret>\") }",
        )) {
            open(file, call)
            val offered = complete()
            assertFalse("$file: $call offers project paths: $offered", ":feature:login" in offered)
            assertTrue("$file: $call shuts others out: $offered", ELSEWHERE in offered)
            closeLookup()
        }
    }

    fun `test nothing else is offered inside a project path`() {
        addOtherContributor()
        for ((file, call) in listOf(
            "app/build.gradle.kts" to "project(\":<caret>\")",
            "app/build.gradle.kts" to "dependencies { implementation(project(\"<caret>\")) }",
            "app/build.gradle.kts" to "rootProject.project(\"<caret>\")",
            "core/build.gradle" to "dependencies { implementation project('<caret>') }",
        )) {
            open(file, call)
            val offered = complete()
            assertSameElements("$file: $call", offered, all)
            closeLookup()
        }
    }

    // `tracker { project("MOBILE") }` is nothing to do with Gradle, but it looks just like it.
    fun `test a bare name that may be someone else's keeps their completions`() {
        addOtherContributor()
        for (call in listOf("tracker { project(\"<caret>\") }", "project(\"<caret>\")")) {
            open("app/build.gradle.kts", call)
            assertContainsElements(complete(), ELSEWHERE, ":core")
            closeLookup()
        }
    }

    private fun addOtherContributor() {
        for (language in listOf("kotlin", "Groovy")) {
            val contributor = CompletionContributorEP(
                language, OtherContributor::class.java.name, DefaultPluginDescriptor("test"),
            )
            ExtensionPointName<CompletionContributorEP>("com.intellij.completion.contributor").point
                .registerExtension(contributor, testRootDisposable)
        }
    }

    fun `test completing in an unclosed string keeps the code after it`() {
        for ((file, quote) in listOf("app/build.gradle.kts" to "\"", "core/build.gradle" to "'")) {
            open(file, "project($quote:co<caret>)\nval x = 1")

            fixture.completeBasic()?.let { fixture.finishLookup(Lookup.NORMAL_SELECT_CHAR) }

            assertEquals(file, "project($quote:core)\nval x = 1", text)
        }
    }

    fun `test a plain kts script in build logic counts`() {
        open("build-logic/convention/helpers.kts", """project(":<caret>")""")

        complete()

        assertEquals("""project(":convention")""", text)
    }

    fun `test a convention plugin offers the main build's projects before a sync`() {
        open("build-logic/convention/src/main/kotlin/android.gradle.kts", """project(":<caret>")""")

        assertSameElements(complete(), all)
    }

    fun `test a file filter in a settings script is not offered as a project`() {
        open(
            "settings.gradle.kts",
            """
            include(":app", ":core")
            include("**/top.gradle.kts")
            fileTree(rootDir) { include("**/build.gradle.kts") }
            copy { include("readme") }
            """,
        )
        open("app/build.gradle.kts", """project(":<caret>")""")

        assertSameElements(complete(), ":app", ":core")
    }

    fun `test includes in loops and conditions are still read`() {
        open(
            "settings.gradle.kts",
            """
            listOf(1).forEach { include(":looped") }
            if (rootDir.exists()) { include(":checked") }
            """,
        )
        open("app/build.gradle.kts", """project(":<caret>")""")

        assertSameElements(complete(), ":checked", ":looped")
    }

    fun `test a module with its own settings script still belongs to the synced build`() {
        write("feature/login/settings.gradle.kts")
        sync()
        open("feature/login/build.gradle.kts", """project(":<caret>")""")

        assertSameElements(complete(), all)
    }

    fun `test a module outside the build's directory belongs to it`() {
        write("side/marker.txt")
        write("main/settings.gradle.kts")
        sync(SyncedModule(":", "main"), SyncedModule(":side", "side"), SyncedModule(":other", "main/other"))
        open("side/build.gradle.kts", """project(":<caret>")""")

        assertSameElements(complete(), ":side", ":other")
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

private const val ELSEWHERE = "from-another-contributor"

/** Stands for whatever else offers completions, so a test can see whether it was let in. */
class OtherContributor : CompletionContributor() {
    override fun fillCompletionVariants(parameters: CompletionParameters, result: CompletionResultSet) {
        result.withPrefixMatcher("").addElement(LookupElementBuilder.create(ELSEWHERE))
    }
}
