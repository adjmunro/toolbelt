package dev.toolbelt.projectpaths

import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.codeInspection.InspectionManager
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskId
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskNotificationListener
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskType
import com.intellij.openapi.externalSystem.service.internal.ExternalSystemProcessingManager
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.DumbModeTestUtils
import dev.toolbelt.core.ToolbeltSettings
import org.jetbrains.plugins.gradle.util.GradleConstants

class UnknownProjectPathInspectionTest : GradleProjectTestCase() {
    /** Our own findings as `severity 'highlighted text' message`, leaving the IDE's out. */
    private fun problems(): List<String> = fixture.doHighlighting()
        .filter { it.inspectionToolId == "ToolbeltUnknownProjectPath" }
        .sortedBy { it.startOffset }
        .map {
            val severity = if (it.severity == HighlightSeverity.WARNING) "warning" else it.severity.name.lowercase()
            "$severity '${text.substring(it.startOffset, it.endOffset)}' ${it.description}"
        }

    /**
     * Runs the inspection's visitor by hand. `doHighlighting` waits for syncing and indexing to end, so it
     * can't show what happens while they are running.
     */
    private fun visitorProblems(): List<String> {
        val holder = ProblemsHolder(InspectionManager.getInstance(project), fixture.file, true)
        val visitor = UnknownProjectPathInspection().buildVisitor(holder, true)
        PsiTreeUtil.processElements(fixture.file) {
            it.accept(visitor)
            true
        }
        return holder.results.map { it.descriptionTemplate }
    }

    private fun unknown(typed: String, path: String = typed) = "warning '$typed' Unknown Gradle project path '$path'"

    fun `test an unknown path is a warning and a near one is offered`() {
        sync()
        open(
            "app/build.gradle.kts",
            """
            dependencies {
                implementation(project(":cor"))
                implementation(project(":core"))
                implementation(project(":"))
                testImplementation(testFixtures(project(path = ":feature:logni")))
            }
            """,
        )

        assertEquals(listOf(unknown(":cor"), unknown(":feature:logni")), problems())

        fixture.editor.caretModel.moveToOffset(text.indexOf(":cor\"") + 1)
        fixture.launchAction(fixture.findSingleIntention("Change to ':core'"))
        fixture.editor.caretModel.moveToOffset(text.indexOf(":feature:logni") + 1)
        fixture.launchAction(fixture.findSingleIntention("Change to ':feature:login'"))

        assertTrue(text, "project(\":core\"))\n    implementation(project(\":core\"))" in text)
        assertTrue(text, "project(path = \":feature:login\")" in text)
        assertEmpty(problems())
    }

    fun `test no fix is offered when nothing is close`() {
        sync()
        open("app/build.gradle.kts", """project(":network<caret>")""")

        assertEquals(listOf(unknown(":network")), problems())
        assertEmpty(fixture.filterAvailableIntentions("Change to"))
    }

    fun `test Groovy scripts are checked and fixed`() {
        sync()
        open("core/build.gradle", """dependencies { implementation project(':Ap') }""")

        assertEquals(listOf(unknown(":Ap")), problems())
        fixture.editor.caretModel.moveToOffset(text.indexOf(":Ap") + 1)
        fixture.launchAction(fixture.findSingleIntention("Change to ':app'"))

        assertEquals("""dependencies { implementation project(':app') }""", text)
    }

    fun `test nothing is flagged before a sync`() {
        open("app/build.gradle.kts", """project(":nope")""")

        assertEmpty(problems())
    }

    fun `test nothing is flagged after a failed sync`() {
        sync(succeeded = false)
        open("app/build.gradle.kts", """project(":nope")""")

        assertEmpty(problems())
    }

    fun `test a later sync starts the checks`() {
        open("app/build.gradle.kts", """project(":nope")""")
        assertEmpty(problems())

        sync()
        DaemonCodeAnalyzer.getInstance(project).restart("test")

        assertEquals(listOf(unknown(":nope")), problems())
    }

    fun `test nothing is flagged while syncing`() {
        sync()
        open("app/build.gradle.kts", """project(":nope")""")
        assertSize(1, visitorProblems())
        // What a real sync tells the processing manager as it starts and ends.
        val sync = ExternalSystemProcessingManager.getInstance() as ExternalSystemTaskNotificationListener
        val task = ExternalSystemTaskId.create(GradleConstants.SYSTEM_ID, ExternalSystemTaskType.RESOLVE_PROJECT, project)
        sync.onStart(rootPath, task)
        try {
            assertEmpty(visitorProblems())
        } finally {
            sync.onEnd(rootPath, task)
        }
        assertSize(1, visitorProblems())
    }

    fun `test nothing is flagged in dumb mode`() {
        sync()
        open("app/build.gradle.kts", """project(":nope")""")

        assertSize(1, visitorProblems())
        DumbModeTestUtils.runInDumbModeSynchronously(project) {
            assertEmpty(visitorProblems())
        }
    }

    fun `test paths that can't be judged are left alone`() {
        sync()
        open(
            "app/build.gradle.kts",
            """
            val name = "x"
            project(":feature:${'$'}name")
            project(":${'$'}{name}")
            findProject(":optional")
            other.project(":nope")
            project(":app", configuration = "nope")
            subprojects { evaluationDependsOn("relative") }
            """,
        )

        assertEmpty(problems())
    }

    fun `test a relative path resolves against the current project`() {
        sync()
        open("feature/build.gradle.kts", """project("login")""")
        assertEmpty(problems())

        open("feature/build.gradle.kts", """project("logim")""")
        assertEquals(listOf(unknown("logim", ":feature:logim")), problems())
        fixture.editor.caretModel.moveToOffset(text.indexOf("logim") + 1)
        fixture.launchAction(fixture.findSingleIntention("Change to 'login'"))
        assertEquals("""project("login")""", text)

        open("app/build.gradle.kts", """rootProject.project("core")
            project("core")""")
        assertEquals(listOf(unknown("core", ":app:core")), problems())
    }

    fun `test an included build resolves paths in itself`() {
        sync()
        open(
            "build-logic/convention/build.gradle.kts",
            """
            project(":convention")
            project(":app")
            """,
        )

        assertEquals(listOf(unknown(":app")), problems())
    }

    fun `test a convention plugin's paths belong to the build that applies it`() {
        sync()
        open(
            "build-logic/convention/src/main/kotlin/android.gradle.kts",
            """
            project(":core")
            project(":nope")
            """,
        )

        assertEquals(listOf(unknown(":nope")), problems())
    }

    fun `test a module included since the last sync is not flagged`() {
        sync()
        open("settings.gradle.kts", """include(":app", ":core", ":feature:login", ":fresh:one")""")
        open(
            "app/build.gradle.kts",
            """
            project(":fresh:one")
            project(":fresh")
            """,
        )

        assertEmpty(problems())
    }

    fun `test a script that is not part of the build is left alone`() {
        sync()
        for (path in listOf("samples/demo/build.gradle.kts", "app/src/test/resources/fixture/x.gradle.kts")) {
            open(path, """project(":nope")""")
            assertEmpty(path, problems())
        }
        write("standalone/settings.gradle.kts")
        open("standalone/build.gradle.kts", """project(":nope")""")
        assertEmpty(problems())
        open("tool.main.kts", """project(":nope")""")
        assertEmpty(problems())
    }

    fun `test modules that live under src are still checked`() {
        sync(*DEFAULT_MODULES, SyncedModule(":deep", "src/main/deep"))
        write("src/main/deep/marker.txt")
        for (script in listOf("src/main/deep/build.gradle.kts", "src/main/deep/extra.gradle.kts")) {
            open(script, """project(":nope")""")
            assertEquals(script, listOf(unknown(":nope")), problems())
        }
    }

    fun `test a script plugin outside any module is checked for full paths only`() {
        sync()
        open(
            "gradle/shared.gradle.kts",
            """
            project(":nope")
            project("relative")
            """,
        )

        assertEquals(listOf(unknown(":nope")), problems())
    }

    fun `test an include without a directory is a weak warning`() {
        write("moved/elsewhere/marker.txt")
        write("renamed/marker.txt")
        sync()
        open(
            "settings.gradle.kts",
            """
            include(":app", ":missing", "feature:gone")
            include(":custom", ":typo")
            project(":custom").projectDir = file("moved/elsewhere")
            project(":typo").projectDir = File(rootDir, "renamde")
            project(":nope").name = "x"
            """,
        )

        assertEquals(
            listOf(
                "weak warning ':missing' No directory for project ':missing' at missing",
                "weak warning 'feature:gone' No directory for project ':feature:gone' at feature/gone",
                "weak warning ':typo' No directory for project ':typo' at renamde",
                unknown(":nope"),
            ),
            problems(),
        )
    }

    fun `test a directory computed by the settings script silences the directory check`() {
        sync()
        open(
            "settings.gradle.kts",
            """
            include(":one", ":two")
            rootProject.children.forEach { it.projectDir = file("modules/${'$'}{it.name}") }
            """,
        )

        assertEmpty(problems())
    }

    fun `test Groovy settings scripts honour a custom directory`() {
        write("groovy/settings.gradle")
        write("groovy/kept/marker.txt")
        sync(SyncedModule(":", "groovy"))
        open(
            "groovy/settings.gradle",
            """
            include ':a', ':b', ':c'
            project(':a').projectDir = file('kept')
            project(':b').projectDir = new File(rootDir, 'kept')
            """,
        )

        assertEquals(listOf("weak warning ':c' No directory for project ':c' at c"), problems())
    }

    fun `test switching the feature off removes the warnings`() {
        sync()
        open("app/build.gradle.kts", """project(":nope")""")
        assertEquals(listOf(unknown(":nope")), problems())

        ToolbeltSettings.getInstance().setEnabled(ProjectPathsFeature.id, false)
        assertEmpty(problems())

        ToolbeltSettings.getInstance().setEnabled(ProjectPathsFeature.id, true)
        assertEquals(listOf(unknown(":nope")), problems())
    }
}
