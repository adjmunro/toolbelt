package nz.adjmunro.toolbelt.diffbase

import com.intellij.icons.AllIcons
import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.InputValidator
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.ui.popup.ListPopup
import com.intellij.openapi.ui.popup.ListPopupStepEx
import com.intellij.openapi.ui.popup.ListSeparator
import com.intellij.openapi.ui.popup.PopupStep
import com.intellij.openapi.ui.popup.util.BaseListPopupStep
import com.intellij.util.ui.EmptyIcon
import com.intellij.util.ui.StatusText
import git4idea.branch.GitBranchUtil
import git4idea.repo.GitRepository
import git4idea.repo.GitRepositoryManager
import javax.swing.Icon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One row of the switcher. [more] opens to the right and holds the less common way to use the same branch. */
sealed interface Choice {
    val text: String
    val detail: String? get() = null
    val section: String? get() = null
    val more: List<Choice> get() = emptyList()

    data class Pick(
        val base: Base?,
        override val text: String,
        override val detail: String? = null,
        override val section: String? = null,
        override val more: List<Choice> = emptyList(),
    ) : Choice

    data object EnterCommit : Choice {
        override val text: String get() = "Commit by Hash…"
    }

    data class OtherRoot(val repository: GitRepository) : Choice {
        override val text: String get() = repository.root.name
        override val section: String get() = "Other Git Roots"
    }
}

object BaseSwitcher {
    /** Looks the branches up in the background and then hands the popup to [show]. */
    fun open(project: Project, repository: GitRepository, show: (ListPopup) -> Unit) {
        val service = DiffBaseService.getInstance(project)
        service.scope.launch {
            val parent = service.findParent(repository)
            withContext(Dispatchers.EDT) {
                val step = Step(project, repository, choices(project, repository, parent), show)
                show(JBPopupFactory.getInstance().createListPopup(step, MAX_ROWS))
            }
        }
    }

    fun choices(project: Project, repository: GitRepository, parent: BaseResolver.Parent?): List<Choice> {
        val branches = repository.branches
        val local = GitBranchUtil.sortBranchesByName(branches.localBranches).map { it.name }.filter { it != repository.currentBranchName }
        val remote = GitBranchUtil.sortBranchesByName(branches.remoteBranches).map { it.name }.filter { !it.endsWith("/HEAD") }
        val recent = DiffBaseStore.getInstance(project).recent(repository.root.path)
        val otherRoots = GitRepositoryManager.getInstance(project).repositories.filter { it != repository }
        return buildList {
            add(Choice.Pick(null, "Off"))
            add(Choice.Pick(Base.Uncommitted, "Uncommitted Changes", "since the last commit"))
            add(
                if (parent == null) Choice.Pick(Base.StackParent, "Stack Parent", "none found")
                else Choice.Pick(Base.StackParent, "Stack Parent: ${parent.name}", parent.reason),
            )
            add(Choice.EnterCommit)
            recent.mapTo(this) { pick(it, "Recent") }
            local.mapTo(this) { branch(Base.local(it), "Local Branches") }
            remote.mapTo(this) { branch(Base.remote(it), "Remote Branches") }
            otherRoots.mapTo(this) { Choice.OtherRoot(it) }
        }
    }

    private fun pick(base: Base, section: String): Choice = when (base) {
        is Base.Commit -> Choice.Pick(base, "${base.title} ${base.subject}".trimEnd(), null, section)
        is Base.Branch -> Choice.Pick(base, base.name, detail(base.mode), section)
        else -> Choice.Pick(base, base.title, null, section)
    }

    private fun branch(fork: Base.Branch, section: String) = Choice.Pick(
        fork, fork.name, null, section,
        listOf(
            Choice.Pick(fork, "From Where I Forked", "only this branch's changes"),
            Choice.Pick(fork.copy(mode = Base.Mode.DIRECT), "Direct", "every difference from its tip"),
        ),
    )

    private fun detail(mode: Base.Mode): String = if (mode == Base.Mode.FORK) "from fork" else "direct"

    private fun enterCommit(project: Project, repository: GitRepository) {
        val validator = object : InputValidator {
            override fun checkInput(input: String): Boolean = input.isNotBlank()

            override fun canClose(input: String): Boolean = checkInput(input)
        }
        val typed = Messages.showInputDialog(project, "Hash, tag or any other revision:", "Diff Base", null, "", validator)?.trim() ?: return
        val service = DiffBaseService.getInstance(project)
        service.scope.launch {
            val commit = service.findCommit(repository, typed)
            withContext(Dispatchers.EDT) {
                if (commit != null) service.pick(repository, commit)
                else Messages.showErrorDialog(project, "There is no commit “$typed” in ${repository.root.name}.", "Diff Base")
            }
        }
    }

    class Step(
        private val project: Project,
        private val repository: GitRepository,
        choices: List<Choice>,
        private val show: (ListPopup) -> Unit,
        title: String? = "Compare ${repository.root.name} With",
    ) : BaseListPopupStep<Choice>(title, choices), ListPopupStepEx<Choice> {
        private val current = DiffBaseStore.getInstance(project).active(repository.root.path, repository.currentBranchName)

        init {
            defaultOptionIndex = choices.indexOfFirst(::isCurrent).coerceAtLeast(0)
        }

        override fun getTextFor(value: Choice): String = value.text

        override fun getSecondaryTextFor(value: Choice): String? = value.detail

        override fun getTooltipTextFor(value: Choice): String? = null

        override fun setEmptyText(emptyText: StatusText) = Unit

        override fun getIconFor(value: Choice): Icon = if (isCurrent(value)) AllIcons.Actions.Checked else EmptyIcon.ICON_16

        override fun getSeparatorAbove(value: Choice): ListSeparator? {
            val above = values.getOrNull(values.indexOf(value) - 1)
            return value.section?.takeIf { it != above?.section }?.let(::ListSeparator)
        }

        override fun isSpeedSearchEnabled(): Boolean = true

        override fun hasSubstep(value: Choice): Boolean = value.more.isNotEmpty()

        // Enter or a click takes the branch. Only the arrow opens the other ways to use it.
        override fun isFinal(value: Choice): Boolean = true

        override fun onChosen(value: Choice, finalChoice: Boolean): PopupStep<*>? {
            if (value.more.isNotEmpty() && !finalChoice) return Step(project, repository, value.more, show, null)
            return doFinalStep {
                when (value) {
                    is Choice.Pick -> DiffBaseService.getInstance(project).pick(repository, value.base)
                    Choice.EnterCommit -> enterCommit(project, repository)
                    is Choice.OtherRoot -> open(project, value.repository, show)
                }
            }
        }

        private fun isCurrent(choice: Choice): Boolean = choice is Choice.Pick && choice.base == current
    }

    private const val MAX_ROWS = 20
}
