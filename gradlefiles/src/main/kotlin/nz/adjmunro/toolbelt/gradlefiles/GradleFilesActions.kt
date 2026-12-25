package nz.adjmunro.toolbelt.gradlefiles

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.ToggleAction
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.DumbAwareAction
import java.awt.datatransfer.StringSelection

/** In the tool window's own menu. */
internal class FollowEditorAction : ToggleAction(), DumbAware {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        super.update(e)
        e.presentation.isEnabledAndVisible = GradleFilesFeature.isEnabled
    }

    override fun isSelected(e: AnActionEvent): Boolean = GradleFilesSettings.getInstance().followEditor

    override fun setSelected(e: AnActionEvent, state: Boolean) {
        GradleFilesSettings.getInstance().followEditor = state
    }
}

internal class CopyModulePathAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible = modulePaths(e).isNotEmpty()
    }

    override fun actionPerformed(e: AnActionEvent) {
        val paths = modulePaths(e).ifEmpty { return }
        CopyPasteManager.getInstance().setContents(StringSelection(paths.joinToString("\n")))
    }

    private fun modulePaths(e: AnActionEvent): List<String> = e.getData(GradleFilesPanel.SELECTED).orEmpty().mapNotNull { it.modulePath }
}
