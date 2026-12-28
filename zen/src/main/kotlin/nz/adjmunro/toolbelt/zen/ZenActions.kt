package nz.adjmunro.toolbelt.zen

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.DumbAwareToggleAction

internal class ToggleZenModeAction : DumbAwareToggleAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        super.update(e)
        e.presentation.isVisible = ZenFeature.isEnabled
        e.presentation.isEnabled = ZenFeature.isEnabled && e.project != null
    }

    override fun isSelected(e: AnActionEvent): Boolean = ZenMode.getInstance().isOn

    override fun setSelected(e: AnActionEvent, state: Boolean) = ZenMode.getInstance().set(state)
}

/** Brings the tool windows back without leaving zen mode. It has no shortcut of its own, but Keymap can give it one. */
internal class RevealToolWindowsAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible = ZenFeature.isEnabled && ZenMode.getInstance().isOn
    }

    override fun actionPerformed(e: AnActionEvent) = ZenMode.getInstance().toggleRevealed()
}
