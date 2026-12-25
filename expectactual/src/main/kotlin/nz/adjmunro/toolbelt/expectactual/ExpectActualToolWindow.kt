package nz.adjmunro.toolbelt.expectactual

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

/** Hidden until the project turns out to be multiplatform. Works in dumb mode, where it says it is waiting. */
class ExpectActualToolWindowFactory : ToolWindowFactory, DumbAware {
    override fun shouldBeAvailable(project: Project): Boolean = false

    override suspend fun manage(toolWindow: ToolWindow, toolWindowManager: ToolWindowManager) {
        val availability = ExpectActualAvailability.getInstance(toolWindow.project)
        availability.changes.collectLatest {
            val available = availability.isAvailable()
            withContext(Dispatchers.EDT) { if (toolWindow.isAvailable != available) toolWindow.isAvailable = available }
        }
    }

    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val panel = ExpectActualPanel(project)
        val content = ContentFactory.getInstance().createContent(panel, null, false)
        content.setDisposer(panel)
        toolWindow.contentManager.addContent(content)
        panel.start()
    }
}

internal object ExpectActualToolWindow {
    const val ID = "Expect/Actual"

    /** Opens the window with [name] in the filter. */
    fun show(project: Project, name: String) {
        val window = ToolWindowManager.getInstance(project).getToolWindow(ID) ?: return
        window.activate { panel(project)?.filterByName(name) }
    }

    fun panel(project: Project): ExpectActualPanel? =
        ToolWindowManager.getInstance(project).getToolWindow(ID)?.contentManagerIfCreated?.contents
            ?.firstNotNullOfOrNull { it.component as? ExpectActualPanel }
}
