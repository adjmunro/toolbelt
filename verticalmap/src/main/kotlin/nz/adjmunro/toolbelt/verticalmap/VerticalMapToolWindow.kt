package nz.adjmunro.toolbelt.verticalmap

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.AnAction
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

/** Needs no index until someone asks for a map, so it is there while the IDE is indexing too. */
class VerticalMapToolWindowFactory : ToolWindowFactory, DumbAware {
    override fun shouldBeAvailable(project: Project): Boolean = VerticalMapFeature.isEnabled

    override suspend fun manage(toolWindow: ToolWindow, toolWindowManager: ToolWindowManager) = VerticalMapFeature.enabled().collectLatest { isOn ->
        withContext(Dispatchers.EDT) { if (toolWindow.isAvailable != isOn) toolWindow.isAvailable = isOn }
    }

    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val panel = VerticalMapPanel(project)
        val content = ContentFactory.getInstance().createContent(panel, null, false)
        content.preferredFocusableComponent = panel.canvas
        content.setDisposer(panel)
        toolWindow.contentManager.addContent(content)
        fun actions(vararg names: String) = names.mapNotNull<String, AnAction> { ActionManager.getInstance().getAction("nz.adjmunro.toolbelt.verticalmap.$it") }
        toolWindow.setTitleActions(actions("Back", "Forward") + panel.zoomButtons + actions("Fit"))
        toolWindow.setAdditionalGearActions(DefaultActionGroup(actions("CopyAsText")))
    }

    companion object {
        const val ID = "Vertical Map"

        /** The one in the tool window of [project]. */
        internal fun panelOf(project: Project): VerticalMapPanel? =
            ToolWindowManager.getInstance(project).getToolWindow(ID)?.contentManager?.contents?.firstNotNullOfOrNull { it.component as? VerticalMapPanel }
    }
}
