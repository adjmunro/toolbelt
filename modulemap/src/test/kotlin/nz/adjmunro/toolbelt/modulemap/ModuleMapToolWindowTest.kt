package nz.adjmunro.toolbelt.modulemap

import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.keymap.KeymapUtil
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.toolWindow.ToolWindowHeadlessManagerImpl.MockToolWindow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import nz.adjmunro.toolbelt.core.ToolbeltSettings
import nz.adjmunro.toolbelt.gradlemodel.testing.SyncedModule
import org.jetbrains.plugins.gradle.settings.GradleProjectSettings
import org.jetbrains.plugins.gradle.settings.GradleSettings

/** When the tool window is there. */
class ModuleMapToolWindowTest : ModuleMapTestCase() {
    private val factory = ModuleMapToolWindowFactory()

    fun `test it is there from the start in a Gradle project`() {
        assertTrue(factory.shouldBeAvailable(project))
        ToolbeltSettings.getInstance().setEnabled(ModuleMapFeature.id, false)
        assertFalse(factory.shouldBeAvailable(project))
    }

    fun `test the title bar has the zoom buttons after the others, and Fit at the end`() {
        val title = ArrayList<AnAction>()
        val toolWindow = object : MockToolWindow(project) {
            override fun setTitleActions(actions: List<AnAction>) {
                title += actions
            }
        }
        factory.createToolWindowContent(project, toolWindow)
        try {
            assertEquals(
                listOf("Show Test Dependencies", "Show Only Connected", "|", "Zoom Out of Module Map", "Zoom In on Module Map", "Module Map at Actual Size", "Fit Module Map"),
                title.map { if (it is Separator) "|" else it.templatePresentation.text },
            )
            // A tooltip takes the key from here.
            for (name in listOf("Zoom Out of Module Map", "Zoom In on Module Map")) {
                assertFalse(name, KeymapUtil.getFirstKeyboardShortcutText(title.first { it.templatePresentation.text == name }).isEmpty())
            }
        } finally {
            toolWindow.contentManager.removeAllContents(true)
        }
    }

    fun `test it comes and goes with Gradle and with the feature`() {
        link()
        val toolWindow = object : MockToolWindow(project) {
            @Volatile var isThere = false
            override fun isAvailable() = isThere
            override fun setAvailable(value: Boolean) { isThere = value }
        }
        assertFalse(factory.shouldBeAvailable(project))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            scope.launch { factory.manage(toolWindow, ToolWindowManager.getInstance(project)) }
            fun waitUntil(available: Boolean, why: String) =
                PlatformTestUtil.waitWithEventsDispatching(why, { toolWindow.isThere == available }, 10)

            GradleSettings.getInstance(project).linkProject(GradleProjectSettings().also { it.externalProjectPath = rootPath })
            waitUntil(true, "a project was linked")
            ToolbeltSettings.getInstance().setEnabled(ModuleMapFeature.id, false)
            waitUntil(false, "the feature was switched off")
            ToolbeltSettings.getInstance().setEnabled(ModuleMapFeature.id, true)
            waitUntil(true, "the feature was switched on")
            GradleSettings.getInstance(project).unlinkExternalProject(rootPath)
            waitUntil(false, "the project was unlinked")
        } finally {
            scope.cancel()
        }
    }

    fun `test it only keeps track of the scripts while the feature is on`() {
        write("settings.gradle.kts", "include(\":app\", \":core\", \":analytics\")")
        write("app/build.gradle.kts", script(":core"))
        write("core/build.gradle.kts")
        write("analytics/build.gradle.kts")
        val app = arrayOf(SyncedModule(":", ""), synced(":app", ":core", ":analytics"), synced(":core"), synced(":analytics"))
        /** What `:app` needs once the script doesn't say anything any more. */
        fun leftOver(): List<String> = read().run { arrows.map { modules[it.to].label } }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            scope.launch { factory.manage(MockToolWindow(project), ToolWindowManager.getInstance(project)) }
            sync(*app)
            save("app/build.gradle.kts", "")
            assertEquals("a plugin adds the other one", listOf(":analytics"), leftOver())

            ToolbeltSettings.getInstance().setEnabled(ModuleMapFeature.id, false)
            save("app/build.gradle.kts", script(":core"))
            sync(*app)
            save("app/build.gradle.kts", "")
            ToolbeltSettings.getInstance().setEnabled(ModuleMapFeature.id, true)
            assertEquals("no one knows which of them the script had", emptyList<String>(), leftOver())
        } finally {
            scope.cancel()
        }
    }
}
