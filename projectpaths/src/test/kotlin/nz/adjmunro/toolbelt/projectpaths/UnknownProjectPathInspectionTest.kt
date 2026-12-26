package nz.adjmunro.toolbelt.projectpaths

import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.codeInspection.InspectionManager
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.externalSystem.model.internal.InternalExternalProjectInfo
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskId
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskNotificationListener
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskType
import com.intellij.openapi.externalSystem.service.internal.ExternalSystemProcessingManager
import com.intellij.openapi.externalSystem.service.project.manage.ProjectDataManagerImpl
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.DumbModeTestUtils
import nz.adjmunro.toolbelt.core.ToolbeltSettings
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

    fun `test an unknown path is a warning`() {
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
    }

    fun `test the fix changes the path to the closest one`() {
        sync()
        for ((typed, closest) in listOf(
            ":cor" to ":core",
            ":feature:logni" to ":feature:login",
            // The right module under the wrong parent, or with none.
            ":authentication:login" to ":feature:login",
            ":login" to ":feature:login",
        )) {
            open("app/build.gradle.kts", """dependencies { implementation(project("$typed<caret>")) }""")

            assertEquals(listOf(unknown(typed)), problems())
            fixture.launchAction(fixture.findSingleIntention("Change to '$closest'"))

            assertEquals("""dependencies { implementation(project("$closest")) }""", text)
            assertEmpty(problems())
        }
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

    fun `test nothing is flagged when a sync fails after a good one`() {
        sync()
        open("app/build.gradle.kts", """project(":nope")""")
        assertNotEmpty(problems())

        // The IDE keeps the model of the good one, which the failed one says nothing about.
        val failed = InternalExternalProjectInfo(GradleConstants.SYSTEM_ID, rootPath, null)
        failed.lastImportTimestamp = System.currentTimeMillis() + 1
        ProjectDataManagerImpl.getInstance().updateExternalProjectData(project, failed)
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
        open("feature/build.gradle.kts", """dependencies { implementation(project("login")) }""")
        assertEmpty(problems())

        open("feature/build.gradle.kts", """dependencies { implementation(project("logim")) }""")
        assertEquals(listOf(unknown("logim", ":feature:logim")), problems())
        fixture.editor.caretModel.moveToOffset(text.indexOf("logim") + 1)
        fixture.launchAction(fixture.findSingleIntention("Change to 'login'"))
        assertEquals("""dependencies { implementation(project("login")) }""", text)

        open(
            "app/build.gradle.kts",
            """
            rootProject.project("core")
            rootProject.project("nope")
            dependencies { implementation(project("core")) }
            """,
        )
        assertEquals(listOf(unknown("nope", ":nope"), unknown("core", ":app:core")), problems())
    }

    fun `test someone else's project function is not flagged`() {
        sync()
        open(
            "app/build.gradle.kts",
            """
            fun project(key: String) = key
            tracker {
                project("MOBILE")
            }
            project("WEB")
            """,
        )

        assertEmpty(problems())
    }

    fun `test a path the script asks about with findProject may be missing`() {
        sync()
        open(
            "app/build.gradle.kts",
            """
            if (findProject(":optional") != null) {
                dependencies { implementation(project(":optional")) }
            }
            project(":nope")
            """,
        )

        assertEquals(listOf(unknown(":nope")), problems())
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

    fun `test a file filter in a settings script is not a project`() {
        sync()
        open(
            "settings.gradle.kts",
            """
            include(":app", ":core", ":feature:login")
            include("**/top.gradle.kts")
            fileTree(rootDir) {
                include("**/build.gradle.kts")
                exclude("build-logic")
            }.forEach { include(":" + it.parentFile.name) }
            """,
        )

        assertEmpty(problems())
    }

    fun `test a file filter in a Groovy settings script is not a project`() {
        write("groovy/lib/build.gradle")
        write("groovy/settings.gradle")
        sync(SyncedModule(":", "groovy"), SyncedModule(":lib", "groovy/lib"))
        open("groovy/settings.gradle", "fileTree('.') { include '**/build.gradle' }.each { include it.parentFile.name }")

        assertEmpty(problems())
    }

    // Each of these could be adding `:fresh:one`, and Gradle hasn't had a look yet.
    fun `test nothing unknown is flagged when settings include in ways we can't read and have changed`() {
        sync()
        val d = '$'
        for (script in listOf(
            """listOf("one").forEach { include(":fresh:${d}it") }""",
            """fun module(path: String) { include(path) }
                module(":fresh:one")""",
            """listOf(":fresh:one").forEach(::include)""",
            """includeFlat("fresh")""",
            """apply(from = "modules.gradle.kts")""",
            """mapOf("a" to ":fresh:one").forEach { (_, path) -> custom { include(path) } }""",
        )) {
            open("settings.gradle.kts", script)
            open("app/build.gradle.kts", """project(":fresh:one")""")
            assertEquals(script, emptyList<String>(), problems())
        }

        // Settings that say all they include are no reason to keep quiet.
        open("settings.gradle.kts", """include(":app", ":core", ":feature:login")""")
        open("app/build.gradle.kts", """project(":fresh:one")""")
        assertEquals(listOf(unknown(":fresh:one")), problems())
    }

    fun `test Groovy settings that include in ways we can't read`() {
        write("groovy/settings.gradle")
        write("groovy/lib/build.gradle")
        sync(SyncedModule(":", "groovy"), SyncedModule(":lib", "groovy/lib"))
        for (script in listOf(
            "['one'].each { include it }",
            "['one'].each { include \":fresh:${'$'}it\" }",
            "['one'].each(this.&include)",
            "apply from: 'modules.gradle'",
        )) {
            open("groovy/settings.gradle", script)
            open("groovy/lib/build.gradle", "project(':fresh')")
            assertEquals(script, emptyList<String>(), problems())
        }
    }

    fun `test an unsaved change to settings counts as a change`() {
        open("settings.gradle.kts", """include(":app"); listOf("one").forEach { include(it) }""")
        val settings = fixture.editor.document
        sync()
        open("app/build.gradle.kts", """project(":nope")""")
        assertEquals(listOf(unknown(":nope")), problems())

        WriteCommandAction.runWriteCommandAction(project) { settings.insertString(0, "// edited\n") }
        PsiDocumentManager.getInstance(project).commitAllDocuments()
        DaemonCodeAnalyzer.getInstance(project).restart("test")

        assertEmpty(problems())
    }

    // A settings script that scans directories doesn't change when a module is added.
    fun `test unchanged settings we can't read in full still flag a typo but not a module on disk`() {
        open("settings.gradle.kts", """include(":app"); listOf("one").forEach { include(it) }""")
        write("scanned/build.gradle.kts")
        sync()
        open(
            "app/build.gradle.kts",
            """
            project(":scanned")
            project(":nope")
            """,
        )

        assertEquals(listOf(unknown(":nope")), problems())
    }

    /** A repository that only holds plugins. Nobody can know which projects its users have. */
    fun `test a convention plugin in a stand-alone plugin build is not checked`() {
        write("plugins/settings.gradle.kts", "include(\":convention\")")
        sync(SyncedModule(":", ""), SyncedModule(":convention", "convention"))
        open("convention/src/main/kotlin/android.gradle.kts", """project(":core:common")""")

        assertEmpty(problems())
    }

    fun `test a convention plugin used by another included build is not flagged`() {
        write("lib-build/settings.gradle.kts", "include(\":lib-core\")")
        write("lib-build/lib-core/build.gradle.kts")
        sync(
            *DEFAULT_MODULES,
            SyncedModule(":", "lib-build", identity = ":lib-build"),
            SyncedModule(":lib-core", "lib-build/lib-core", identity = ":lib-build:lib-core"),
        )
        open(
            "build-logic/convention/src/main/kotlin/lib.gradle.kts",
            """
            project(":lib-core")
            project(":nope")
            """,
        )

        assertEquals(listOf(unknown(":nope")), problems())
    }

    fun `test a submodule's own settings script is not checked against the build around it`() {
        write("feature/login/settings.gradle.kts")
        sync()
        open("feature/login/settings.gradle.kts", """include(":only-when-alone")""")

        assertEmpty(problems())
    }

    fun `test includes with odd shapes`() {
        sync()
        open(
            "settings.gradle.kts",
            """
            include(":app")
            sourceControl { }
            fun module(path: String, dir: String) { include(path); project(path).projectDir = file(dir) }
            module(":x", "elsewhere/x")
            include(":y"); project(":y").apply { projectDir = file("elsewhere/y") }
            """,
        )

        assertEmpty(problems())
    }

    fun `test a directory that can't be read off the settings script is not reported`() {
        write("kept/marker.txt")
        sync()
        open(
            "settings.gradle.kts",
            """
            include(":a", ":b", ":c", ":d", ":e")
            val custom = "x"
            project(":a").projectDir = file(custom)
            project(":b").projectDir = rootDir.resolve("kept")
            project(":c").projectDir = settingsDir.resolve("gone")
            project(":d").projectDir = custom.resolve("y")
            """,
        )

        assertEquals(
            listOf(
                "weak warning ':c' No directory for project ':c' at gone",
                "weak warning ':e' No directory for project ':e' at e",
            ),
            problems(),
        )
    }

    fun `test setProjectDir silences the directory check`() {
        write("groovy/settings.gradle")
        sync(SyncedModule(":", "groovy"))
        open("settings.gradle.kts", """include(":a", ":b"); project(":a").setProjectDir(file("x"))""")
        assertEmpty(problems())

        open("groovy/settings.gradle", "include ':a', ':b'\nproject(':a').setProjectDir(file('x'))")
        assertEmpty(problems())
    }

    fun `test a settings plugin's includes have no directory to check`() {
        sync()
        open("build-logic/convention/src/main/kotlin/x.settings.gradle.kts", """include(":nowhere")""")

        assertEmpty(problems())
    }
}
