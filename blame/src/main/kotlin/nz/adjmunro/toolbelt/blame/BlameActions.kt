package nz.adjmunro.toolbelt.blame

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.DumbAwareToggleAction
import com.intellij.openapi.project.Project
import com.intellij.vcs.log.impl.HashImpl
import com.intellij.vcs.log.impl.VcsLogNavigationUtil
import java.awt.datatransfer.StringSelection

/** Hidden unless the caret's line has a commit. */
abstract class CaretLineCommitAction : DumbAwareAction() {
    // The caret and the document's change tracker belong to the EDT, and the lookup only reads memory.
    override fun getActionUpdateThread() = ActionUpdateThread.EDT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible = commit(e) != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        perform(e.project ?: return, commit(e) ?: return)
    }

    protected abstract fun perform(project: Project, commit: LineBlame.Committed)

    private fun commit(e: AnActionEvent): LineBlame.Committed? {
        val project = e.project ?: return null
        val editor = e.getData(CommonDataKeys.EDITOR)?.takeIf { it.editorKind == EditorKind.MAIN_EDITOR } ?: return null
        val line = editor.caretModel.primaryCaret.logicalPosition.line
        return project.service<BlameAnnotations>().blame(editor.document, line) as? LineBlame.Committed
    }
}

class CopyCommitRefAction : CaretLineCommitAction() {
    override fun perform(project: Project, commit: LineBlame.Committed) =
        CopyPasteManager.getInstance().setContents(StringSelection(commit.hash))
}

class ShowCommitInLogAction : CaretLineCommitAction() {
    override fun perform(project: Project, commit: LineBlame.Committed) = showInLog(project, commit)
}

class ToggleInlineBlameAction : DumbAwareToggleAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        super.update(e)
        e.presentation.isEnabled = BlameFeature.isEnabled
    }

    override fun isSelected(e: AnActionEvent): Boolean = BlameSettings.getInstance().state.inline

    override fun setSelected(e: AnActionEvent, state: Boolean) = BlameSettings.getInstance().change { it.copy(inline = state) }
}

internal fun showInLog(project: Project, commit: LineBlame.Committed) {
    VcsLogNavigationUtil.jumpToRevisionAsync(project, commit.root, HashImpl.build(commit.hash), null)
}
