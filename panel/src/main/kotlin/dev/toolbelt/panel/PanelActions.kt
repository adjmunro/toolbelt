package dev.toolbelt.panel

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.PlatformDataKeys
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowManager

internal abstract class PanelAction(private val needsPanel: Boolean = true) : DumbAwareAction() {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

    final override fun update(e: AnActionEvent) {
        val project = e.project
        if (project == null || project.isDefault || !PanelFeature.isEnabled) {
            e.presentation.isEnabledAndVisible = false
            return
        }
        val panel = ControlPanel.getInstance(project)
        e.presentation.isVisible = true
        e.presentation.isEnabled = panel.isOpen || !needsPanel
        if (e.presentation.isEnabled) update(e, panel)
    }

    final override fun actionPerformed(e: AnActionEvent) {
        if (PanelFeature.isEnabled) perform(e, ControlPanel.getInstance(e.project ?: return))
    }

    protected open fun update(e: AnActionEvent, panel: ControlPanel) = Unit
    protected abstract fun perform(e: AnActionEvent, panel: ControlPanel)
}

/** Brings it to the front if it's open already. */
internal class OpenPanelAction : PanelAction(needsPanel = false) {
    override fun perform(e: AnActionEvent, panel: ControlPanel) {
        panel.open()
    }
}

internal class ClosePanelAction : PanelAction() {
    override fun perform(e: AnActionEvent, panel: ControlPanel) = panel.close()
}

internal class NewTabAction : PanelAction() {
    override fun perform(e: AnActionEvent, panel: ControlPanel) = panel.addTab()
}

internal class RenameTabAction : PanelAction() {
    override fun perform(e: AnActionEvent, panel: ControlPanel) = panel.renameSelected()
}

internal class CloseTabAction : PanelAction() {
    override fun perform(e: AnActionEvent, panel: ControlPanel) = panel.closeTab(panel.state.selected)
}

internal abstract class StepAction(private val step: Int, private val move: Boolean) : PanelAction() {
    override fun update(e: AnActionEvent, panel: ControlPanel) {
        val tabs = panel.state.tabs
        e.presentation.isEnabled = if (move) panel.state.selected + step in tabs.indices else tabs.size > 1
    }

    override fun perform(e: AnActionEvent, panel: ControlPanel) {
        val selected = panel.state.selected
        if (move) panel.moveTab(selected, selected + step) else panel.selectNext(step)
    }
}

internal class NextTabAction : StepAction(1, move = false)
internal class PreviousTabAction : StepAction(-1, move = false)
internal class MoveTabRightAction : StepAction(1, move = true)
internal class MoveTabLeftAction : StepAction(-1, move = true)

internal abstract class ToolWindowAction(needsPanel: Boolean) : PanelAction(needsPanel) {
    /** The one whose menu this is, or else the one with the focus. */
    protected fun toolWindow(e: AnActionEvent): ToolWindow? {
        e.getData(PlatformDataKeys.TOOL_WINDOW)?.let { return it }
        val manager = ToolWindowManager.getInstance(e.project ?: return null)
        return manager.activeToolWindowId?.let(manager::getToolWindow)
    }
}

internal class MoveInAction : ToolWindowAction(needsPanel = false) {
    override fun update(e: AnActionEvent, panel: ControlPanel) {
        val toolWindow = toolWindow(e)
        e.presentation.isEnabledAndVisible = toolWindow != null && !panel.isInPanel(toolWindow.id)
    }

    override fun perform(e: AnActionEvent, panel: ControlPanel) {
        toolWindow(e)?.let { panel.moveIn(it.id) }
    }
}

internal class MoveOutAction : ToolWindowAction(needsPanel = false) {
    override fun update(e: AnActionEvent, panel: ControlPanel) {
        val toolWindow = toolWindow(e)
        e.presentation.isEnabledAndVisible = toolWindow != null && panel.isInPanel(toolWindow.id)
    }

    override fun perform(e: AnActionEvent, panel: ControlPanel) {
        toolWindow(e)?.let { panel.moveOut(it.id) }
    }
}
