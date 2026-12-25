package nz.adjmunro.toolbelt.diffbase

import com.intellij.codeInsight.hint.HintManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.ScrollType
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.DumbAwareToggleAction
import com.intellij.openapi.project.Project
import com.intellij.vcs.log.VcsLogDataKeys
import git4idea.GitBranch
import git4idea.actions.branch.GitSingleBranchAction
import git4idea.repo.GitRepository
import git4idea.repo.GitRepositoryManager

/** The root of the file in the event, or else the one the user is working in. */
private fun repository(event: AnActionEvent): GitRepository? {
    val project = event.project ?: return null
    if (!DiffBaseFeature.isEnabled) return null
    val file = event.getData(CommonDataKeys.VIRTUAL_FILE)
    return file?.let(GitRepositoryManager.getInstance(project)::getRepositoryForFileQuick)
        ?: DiffBaseService.getInstance(project).currentRepository()
}

/** Off and back to the last base. */
class ToggleDiffBaseAction : DumbAwareToggleAction() {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        super.update(e)
        e.presentation.isEnabledAndVisible = repository(e) != null
    }

    override fun isSelected(e: AnActionEvent): Boolean =
        repository(e)?.let { DiffBaseStore.getInstance(it.project).active(it.root.path, it.currentBranchName) } != null

    override fun setSelected(e: AnActionEvent, state: Boolean) {
        val repository = repository(e) ?: return
        if (state != isSelected(e)) DiffBaseService.getInstance(repository.project).toggle(repository)
    }
}

class SwitchDiffBaseAction : DumbAwareAction() {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible = repository(e) != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        val repository = repository(e) ?: return
        BaseSwitcher.open(repository.project, repository) { it.showCenteredInCurrentWindow(repository.project) }
    }
}

abstract class GoToDifferenceAction(private val isForward: Boolean) : DumbAwareAction() {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

    override fun update(e: AnActionEvent) {
        val editor = e.getData(CommonDataKeys.EDITOR)
        e.presentation.isVisible = DiffBaseFeature.isEnabled
        e.presentation.isEnabled = editor != null && differences(e.project, editor).isNotEmpty()
    }

    override fun actionPerformed(e: AnActionEvent) {
        val editor = e.getData(CommonDataKeys.EDITOR) ?: return
        val caret = editor.caretModel.logicalPosition.line
        val lines = differences(e.project, editor).map { it.lines }
        // A block the caret is in doesn't count as the next one, nor as the previous one.
        val target = if (isForward) lines.find { it.first > caret } else lines.findLast { maxOf(it.end, it.first + 1) <= caret }
        if (target == null) {
            HintManager.getInstance().showInformationHint(editor, if (isForward) "No more differences below" else "No more differences above")
            return
        }
        // Lines deleted from the end of the file sit below the last line.
        val line = target.first.coerceAtMost(editor.document.lineCount - 1).coerceAtLeast(0)
        editor.caretModel.removeSecondaryCarets()
        editor.selectionModel.removeSelection()
        editor.caretModel.moveToOffset(if (editor.document.textLength == 0) 0 else editor.document.getLineStartOffset(line))
        editor.scrollingModel.scrollToCaret(ScrollType.CENTER)
    }

    private fun differences(project: Project?, editor: Editor): List<Difference> =
        project?.let(DiffBaseService::ifActive)?.differences(editor).orEmpty()
}

class NextDifferenceAction : GoToDifferenceAction(isForward = true)

class PreviousDifferenceAction : GoToDifferenceAction(isForward = false)

/** In the context menu of a commit in the Git log. */
class HighlightSinceCommitAction : DumbAwareAction() {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible = DiffBaseFeature.isEnabled && selected(e) != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val (repository, hash) = selected(e) ?: return
        val subject = e.getData(VcsLogDataKeys.VCS_LOG_COMMIT_SELECTION)?.cachedMetadata?.singleOrNull()
            ?.takeIf { it.id.asString() == hash }?.subject.orEmpty()
        DiffBaseService.getInstance(project).pick(repository, Base.Commit(hash, subject))
    }

    private fun selected(e: AnActionEvent): Pair<GitRepository, String>? {
        val project = e.project ?: return null
        val commit = e.getData(VcsLogDataKeys.VCS_LOG_COMMIT_SELECTION)?.commits?.singleOrNull() ?: return null
        val repository = GitRepositoryManager.getInstance(project).getRepositoryForRootQuick(commit.root) ?: return null
        return repository to commit.hash.asString()
    }
}

/** In the menu of a branch, both in the branches popup and next to the Git log. */
class HighlightFromBranchAction : GitSingleBranchAction({ "Highlight Changes Since Fork" }) {
    override fun isEnabledForRef(ref: GitBranch, repositories: List<GitRepository>): Boolean =
        DiffBaseFeature.isEnabled && repositories.any { ref != it.currentBranch }

    override fun actionPerformed(e: AnActionEvent, project: Project, repositories: List<GitRepository>, reference: GitBranch) {
        val service = DiffBaseService.getInstance(project)
        for (repository in repositories) {
            if (reference != repository.currentBranch) service.pick(repository, Base.Branch(reference.fullName, Base.Mode.FORK))
        }
    }
}
