package nz.adjmunro.toolbelt.modulemap

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.ui.content.ContentFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext
import nz.adjmunro.toolbelt.core.FeatureToggleListener
import nz.adjmunro.toolbelt.gradlemodel.GradleChanges
import nz.adjmunro.toolbelt.gradlemodel.linkedGradleRoots
import org.jetbrains.plugins.gradle.settings.GradleSettings

/** Only there for a project that uses Gradle. Needs no index, so it is there while the IDE is indexing too. */
class ModuleMapToolWindowFactory : ToolWindowFactory, DumbAware {
    override fun shouldBeAvailable(project: Project): Boolean =
        ModuleMapFeature.isEnabled && GradleSettings.getInstance(project).linkedProjectsSettings.isNotEmpty()

    override suspend fun manage(toolWindow: ToolWindow, toolWindowManager: ToolWindowManager) {
        val project = toolWindow.project
        GradleChanges.getInstance(project).links.collectLatest {
            val available = ModuleMapFeature.isEnabled && readAction { linkedGradleRoots(project).isNotEmpty() }
            withContext(Dispatchers.EDT) { if (toolWindow.isAvailable != available) toolWindow.isAvailable = available }
        }
    }

    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val panel = ModuleMapPanel(project)
        val content = ContentFactory.getInstance().createContent(panel, null, false)
        content.preferredFocusableComponent = panel.canvas
        content.setDisposer(panel)
        toolWindow.contentManager.addContent(content)
        toolWindow.setTitleActions(TITLE_ACTIONS.mapNotNull<String, AnAction>(ActionManager.getInstance()::getAction))
        panel.start()
    }

    companion object {
        const val ID = "Module Map"
        private val TITLE_ACTIONS = listOf("ShowTestDependencies", "ShowOnlyConnected", "Fit").map { "nz.adjmunro.toolbelt.modulemap.$it" }
    }
}

internal class ModuleMapToggleListener : FeatureToggleListener {
    override fun featureToggled(featureId: String, enabled: Boolean) {
        if (featureId == ModuleMapFeature.id) ProjectManager.getInstance().openProjects.forEach(GradleChanges::changed)
    }
}
