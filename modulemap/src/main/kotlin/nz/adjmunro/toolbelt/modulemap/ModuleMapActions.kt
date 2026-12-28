package nz.adjmunro.toolbelt.modulemap

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.ToggleAction
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.wm.ToolWindowManager
import nz.adjmunro.toolbelt.canvas.Zoom
import nz.adjmunro.toolbelt.canvas.ZoomAction
import java.awt.datatransfer.StringSelection

/** The map the event came from. The buttons at the top of the tool window aren't in it, and neither is a shortcut elsewhere. */
private fun panel(e: AnActionEvent): ModuleMapPanel? = if (!ModuleMapFeature.isEnabled) null else e.getData(ModuleMapPanel.PANEL)
    ?: e.project?.let(ToolWindowManager::getInstance)?.getToolWindow(ModuleMapToolWindowFactory.ID)?.contentManagerIfCreated
        ?.contents?.firstNotNullOfOrNull { it.component as? ModuleMapPanel }

internal class OpenBuildFileAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val module = e.getData(ModuleMapPanel.SELECTED)
        e.presentation.isVisible = module != null
        e.presentation.isEnabled = module?.script != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        e.getData(ModuleMapPanel.PANEL)?.openSelected()
    }
}

internal class CopyModulePathAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible = e.getData(ModuleMapPanel.SELECTED) != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        e.getData(ModuleMapPanel.SELECTED)?.let { CopyPasteManager.getInstance().setContents(StringSelection(it.path)) }
    }
}

internal class ShowOnlyConnectedAction : ToggleAction(), DumbAware {
    // It asks the map what is selected.
    override fun getActionUpdateThread() = ActionUpdateThread.EDT

    override fun update(e: AnActionEvent) {
        super.update(e)
        val panel = panel(e)
        val isPossible = panel != null && (panel.around != null || panel.canvas.selectedModule() != null)
        e.presentation.isEnabled = isPossible
        e.presentation.isVisible = isPossible || !e.isFromContextMenu
    }

    /** In the menu it is about the module that was clicked, which can be another one than the map is about now. */
    override fun isSelected(e: AnActionEvent): Boolean {
        val panel = panel(e) ?: return false
        val around = panel.around ?: return false
        val selected = panel.canvas.selectedModule()
        return !e.isFromContextMenu || selected == null || selected.key == around
    }

    override fun setSelected(e: AnActionEvent, state: Boolean) {
        val panel = panel(e) ?: return
        panel.showOnlyConnected(if (state) panel.canvas.selectedModule()?.key else null)
    }
}

internal class ShowTestDependenciesAction : ToggleAction(), DumbAware {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        super.update(e)
        e.presentation.isEnabledAndVisible = ModuleMapFeature.isEnabled
    }

    override fun isSelected(e: AnActionEvent): Boolean = ModuleMapSettings.getInstance().showTests

    override fun setSelected(e: AnActionEvent, state: Boolean) {
        ModuleMapSettings.getInstance().showTests = state
    }
}

internal class FitModuleMapAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.EDT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabled = panel(e)?.canvas?.drawing?.modules?.isNotEmpty() == true
    }

    override fun actionPerformed(e: AnActionEvent) {
        panel(e)?.canvas?.fit()
    }
}

internal class ZoomOutModuleMapAction : ZoomAction(Zoom.OUT, { panel(it)?.canvas })

internal class ZoomInModuleMapAction : ZoomAction(Zoom.IN, { panel(it)?.canvas })

internal class ActualSizeModuleMapAction : ZoomAction(Zoom.ACTUAL_SIZE, { panel(it)?.canvas })
