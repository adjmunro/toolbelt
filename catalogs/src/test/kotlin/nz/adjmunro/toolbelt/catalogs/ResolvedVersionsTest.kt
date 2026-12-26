package nz.adjmunro.toolbelt.catalogs

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.service
import com.intellij.openapi.externalSystem.model.execution.ExternalSystemTaskExecutionSettings
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.replaceService
import nz.adjmunro.toolbelt.core.ToolbeltSettings
import org.jetbrains.plugins.gradle.model.DefaultGradleConfiguration
import org.jetbrains.plugins.gradle.model.DefaultGradleExtensions
import org.jetbrains.plugins.gradle.model.GradleExtensions
import org.jetbrains.plugins.gradle.settings.GradleExtensionsSettings
import org.jetbrains.plugins.gradle.util.GradleConstants

class ResolvedVersionsTest : CatalogTestCase() {
    private val catalog = """
        [versions]
        v = "1.0"
        [libraries]
        raised = { module = "a:raised", version.ref = "v" }
        same = "a:same:1.0"
        managed = { module = "a:managed" }
        multi = "a:multi:1.0"
        unused = "a:unused:1.0"
        """

    private fun sync(modules: Map<String, List<String>>, importedAt: Long = Long.MAX_VALUE) =
        FakeSync.run(project, myFixture.file.virtualFile.parent.parent.path, modules, importedAt)

    private val usual = mapOf(
        ":app" to listOf("a:raised:1.2@aar", "a:same:1.0", "a:managed:3.0", "a:multi-jvm:1.0"),
        ":lib" to listOf("a:raised:1.1", "a:same:1.0"),
    )

    private fun lineHints() = hints().associate { myFixture.editor.document.getLineNumber(it.offset) + 1 to it.text }

    fun `test shows what Gradle resolved when it differs`() {
        openCatalog(catalog)
        assertEmpty("nothing before a sync", hints())
        sync(usual)
        assertEquals(mapOf(4 to "resolved 1.2, 1.1", 6 to "resolved 3.0"), lineHints())
        assertEquals(
            "Gradle resolved 1.2 in :app. Gradle resolved 1.1 in :lib. The catalogue declares 1.0.",
            hints().first().tooltip,
        )
    }

    fun `test a multiplatform library resolves to its platform's artefact`() {
        openCatalog(catalog)
        sync(mapOf(":app" to listOf("a:multi-android:1.4@aar"), ":lib" to listOf("a:multi-jvm:1.3", "a:multi-js:9.9")))
        assertEquals(mapOf(7 to "resolved 1.4, 1.3"), lineHints())
    }

    fun `test the tooltip names a few modules and counts the rest`() {
        openCatalog(catalog)
        sync((1..9).associate { ":m$it" to listOf("a:same:1.1") })
        assertEquals("Gradle resolved 1.1 in :m1, :m2, :m3, :m4, :m5 and 4 more. The catalogue declares 1.0.", hints().single().tooltip)
    }

    fun `test an edited catalogue says nothing until the next sync`() {
        openCatalog(catalog)
        sync(usual)
        assertNotEmpty(hints())
        WriteCommandAction.runWriteCommandAction(project) { myFixture.editor.document.insertString(0, "# edited\n") }
        assertEmpty(hints())
        FileDocumentManager.getInstance().saveAllDocuments()
        sync(usual, importedAt = 1)
        assertEmpty("the sync is older than the file", hints())
        sync(usual)
        assertNotEmpty(hints())
    }

    fun `test switching off and on again`() {
        openCatalog(catalog)
        sync(usual)
        settings.change { it.copy(resolvedVersions = false) }
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        assertEmpty(hints())
        settings.change { it.copy(resolvedVersions = true) }
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        assertSize(2, hints())
        ToolbeltSettings.getInstance().setEnabled("catalogs", false)
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        assertEmpty(hints())
    }

    private class RecordingRunner : GradleTaskRunner {
        val runs = mutableListOf<ExternalSystemTaskExecutionSettings>()
        override fun run(settings: ExternalSystemTaskExecutionSettings) { runs += settings }
    }

    private fun configurations(module: String, vararg names: String) {
        val root = myFixture.file.virtualFile.parent.parent.path
        val extensions = DefaultGradleExtensions()
        extensions.configurations += names.map { DefaultGradleConfiguration(it, null, true, false, emptyList(), false) }
        GradleExtensionsSettings.getInstance(project).add(root, mapOf<String, GradleExtensions>(module to extensions))
    }

    private fun recordRuns() = RecordingRunner().also {
        project.replaceService(GradleTaskRunner::class.java, it, testRootDisposable)
    }

    /** The tests below replace it, so this is the only one that creates the real thing. */
    fun `test the IDE can create the runner that starts Gradle`() {
        assertInstanceOf(project.service<GradleTaskRunner>(), IdeGradleTaskRunner::class.java)
    }

    fun `test why runs dependencyInsight for the module that got another version`() {
        openCatalog(catalog)
        sync(mapOf(":app" to listOf("a:raised:1.2"), ":lib" to listOf("a:raised:1.0")))
        configurations(":app", "debugRuntimeClasspath", "releaseRuntimeClasspath", "debugUnitTestRuntimeClasspath", "implementation")
        val runner = recordRuns()
        assertEmpty(runner.runs)

        myFixture.editor.caretModel.moveToOffset(myFixture.editor.document.text.indexOf("raised"))
        myFixture.testAction(ActionManager.getInstance().getAction("nz.adjmunro.toolbelt.catalogs.why"))
        PlatformTestUtil.waitWithEventsDispatching("Gradle was never asked", { runner.runs.isNotEmpty() }, 30)

        val run = runner.runs.single()
        assertEquals(
            listOf(":app:dependencyInsight", "--dependency", "a:raised", "--configuration", "debugRuntimeClasspath"), run.taskNames,
        )
        assertEquals(myFixture.file.virtualFile.parent.parent.path, run.externalProjectPath)
        assertEquals(GradleConstants.SYSTEM_ID.id, run.externalSystemIdString)
    }

    fun `test why works in a build with one project`() {
        openCatalog(catalog)
        sync(mapOf(":" to listOf("a:raised:1.2")))
        configurations(":", "runtimeClasspath")
        val runner = recordRuns()
        myFixture.editor.caretModel.moveToOffset(myFixture.editor.document.text.indexOf("raised"))
        myFixture.testAction(ActionManager.getInstance().getAction("nz.adjmunro.toolbelt.catalogs.why"))
        PlatformTestUtil.waitWithEventsDispatching("Gradle was never asked", { runner.runs.isNotEmpty() }, 30)
        assertEquals(":dependencyInsight", runner.runs.single().taskNames.first())
    }

    fun `test why is offered on libraries only`() {
        openCatalog(catalog)
        fun offered(at: String): Boolean {
            myFixture.editor.caretModel.moveToOffset(myFixture.editor.document.text.indexOf(at))
            return myFixture.testAction(ActionManager.getInstance().getAction("nz.adjmunro.toolbelt.catalogs.why").let(::Probe)).isEnabledAndVisible
        }
        assertTrue(offered("same"))
        assertFalse(offered("v = "))
        settings.change { it.copy(resolvedVersions = false) }
        assertFalse(offered("same"))
    }

    /** Asks the action whether it applies without running it. */
    private class Probe(private val action: AnAction) : AnAction() {
        override fun getActionUpdateThread() = action.actionUpdateThread
        override fun update(e: AnActionEvent) = action.update(e)
        override fun actionPerformed(e: AnActionEvent) = Unit
    }

    fun `test picks the configuration a person most likely means`() {
        assertEquals(listOf("runtimeClasspath"), Configurations.best(listOf("compileClasspath", "runtimeClasspath", "testRuntimeClasspath")))
        assertEquals(
            listOf("freeDebugRuntimeClasspath", "paidDebugRuntimeClasspath"),
            Configurations.best(listOf("paidDebugRuntimeClasspath", "freeDebugRuntimeClasspath", "freeReleaseRuntimeClasspath", "freeDebugAndroidTestRuntimeClasspath")),
        )
        assertEquals(listOf("jvmRuntimeClasspath"), Configurations.best(listOf("jvmRuntimeClasspath", "jvmTestRuntimeClasspath")))
        assertEmpty(Configurations.best(listOf("implementation")))
    }
}
