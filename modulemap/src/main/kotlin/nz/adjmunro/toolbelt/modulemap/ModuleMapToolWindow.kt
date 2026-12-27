package nz.adjmunro.toolbelt.modulemap

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.ui.content.ContentFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nz.adjmunro.toolbelt.gradlemodel.GradleChanges
import nz.adjmunro.toolbelt.gradlemodel.linkedGradleRoots
import nz.adjmunro.toolbelt.gradlemodel.rememberScripts
import org.jetbrains.plugins.gradle.settings.GradleSettings

/** Only there for a project that uses Gradle. Needs no index, so it is there while the IDE is indexing too. */
class ModuleMapToolWindowFactory : ToolWindowFactory, DumbAware {
    override fun shouldBeAvailable(project: Project): Boolean =
        ModuleMapFeature.isEnabled && GradleSettings.getInstance(project).linkedProjectsSettings.isNotEmpty()

    @OptIn(ExperimentalCoroutinesApi::class)
    override suspend fun manage(toolWindow: ToolWindow, toolWindowManager: ToolWindowManager): Unit = coroutineScope {
        val project = toolWindow.project
        // Switched off, it neither listens nor remembers anything.
        launch { ModuleMapFeature.enabled().collectLatest { isOn -> if (isOn) rememberScripts(project) } }
        ModuleMapFeature.enabled()
            .flatMapLatest { isOn ->
                if (isOn) GradleChanges.getInstance(project).links.map { readAction { linkedGradleRoots(project).isNotEmpty() } } else flowOf(false)
            }
            .collectLatest { available ->
                withContext(Dispatchers.EDT) { if (toolWindow.isAvailable != available) toolWindow.isAvailable = available }
            }
    }

    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val panel = ModuleMapPanel(project)
        val content = ContentFactory.getInstance().createContent(panel, null, false)
        content.preferredFocusableComponent = panel.canvas
        content.setDisposer(panel)
        toolWindow.contentManager.addContent(content)
        fun actions(vararg names: String) = names.mapNotNull<String, AnAction> { ActionManager.getInstance().getAction("nz.adjmunro.toolbelt.modulemap.$it") }
        toolWindow.setTitleActions(actions("ShowTestDependencies", "ShowOnlyConnected") + panel.zoomButtons + actions("Fit"))
        panel.start()
    }

    companion object {
        const val ID = "Module Map"
    }
}
