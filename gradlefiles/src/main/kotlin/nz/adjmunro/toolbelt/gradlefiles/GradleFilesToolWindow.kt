package nz.adjmunro.toolbelt.gradlefiles

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.ui.content.ContentFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext
import nz.adjmunro.toolbelt.gradlemodel.GradleChanges
import org.jetbrains.plugins.gradle.settings.GradleSettings

/** Only there for a project that uses Gradle. Needs no index, so it is there while the IDE is indexing too. */
class GradleFilesToolWindowFactory : ToolWindowFactory, DumbAware {
    override fun shouldBeAvailable(project: Project): Boolean =
        GradleFilesFeature.isEnabled && GradleSettings.getInstance(project).linkedProjectsSettings.isNotEmpty()

    override suspend fun manage(toolWindow: ToolWindow, toolWindowManager: ToolWindowManager) {
        val files = GradleFiles.getInstance(toolWindow.project)
        GradleChanges.getInstance(toolWindow.project).links.collectLatest {
            val available = files.isAvailable()
            withContext(Dispatchers.EDT) { if (toolWindow.isAvailable != available) toolWindow.isAvailable = available }
        }
    }

    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val panel = GradleFilesPanel(project)
        val content = ContentFactory.getInstance().createContent(panel, null, false)
        content.preferredFocusableComponent = panel.list
        content.setDisposer(panel)
        toolWindow.contentManager.addContent(content)
        ActionManager.getInstance().getAction("nz.adjmunro.toolbelt.gradlefiles.FollowEditor")
            ?.let { toolWindow.setAdditionalGearActions(DefaultActionGroup(it)) }
        panel.start()
    }
}
