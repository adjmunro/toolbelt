package dev.toolbelt.diffbase

import com.intellij.dvcs.repo.VcsRepositoryMappingListener
import com.intellij.icons.AllIcons
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileEditorManagerEvent
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.text.HtmlBuilder
import com.intellij.openapi.util.text.HtmlChunk
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.wm.CustomStatusBarWidget
import com.intellij.openapi.wm.StatusBar
import com.intellij.openapi.wm.StatusBarWidget
import com.intellij.openapi.wm.StatusBarWidgetFactory
import com.intellij.openapi.wm.impl.status.TextPanel
import com.intellij.openapi.wm.impl.status.widget.StatusBarWidgetsManager
import com.intellij.ui.ClickListener
import com.intellij.ui.awt.RelativePoint
import com.intellij.util.ui.JBUI
import git4idea.repo.GitRepository
import git4idea.repo.GitRepositoryChangeListener
import git4idea.repo.GitRepositoryManager
import java.awt.Point
import java.awt.event.MouseEvent
import javax.swing.Icon
import javax.swing.JComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class DiffBaseWidgetFactory : StatusBarWidgetFactory {
    override fun getId(): String = ID

    override fun getDisplayName(): String = "Diff Base"

    override fun isAvailable(project: Project): Boolean =
        DiffBaseFeature.isEnabled && GitRepositoryManager.getInstance(project).repositories.isNotEmpty()

    override fun createWidget(project: Project, scope: CoroutineScope): StatusBarWidget = DiffBaseWidget(project, scope)

    companion object {
        const val ID: String = "dev.toolbelt.diffbase"

        /** Adds or removes the widget after the toggle or the project's Git roots changed. */
        fun update(project: Project) {
            if (!project.isDisposed) project.service<StatusBarWidgetsManager>().updateWidget(DiffBaseWidgetFactory::class.java)
        }
    }
}

/** Git roots are found some time after the project opens, and can come and go. */
class DiffBaseRootsListener(private val project: Project) : VcsRepositoryMappingListener {
    override fun mappingChanged() = DiffBaseWidgetFactory.update(project)
}

/** What the widget says, apart from how it looks. */
data class WidgetText(val text: String, val tooltip: String, val icon: Icon) {
    companion object {
        private const val MAX_LENGTH = 40

        fun of(status: RootStatus?, root: String, showRoot: Boolean): WidgetText {
            val prefix = if (showRoot) "$root: " else ""
            fun line(text: String) = "$prefix$text"
            if (status == null) return WidgetText("Diff: off", line("Pick a commit or branch to compare the project with."), AllIcons.Actions.Diff)
            return when (val resolution = status.resolution) {
                null -> WidgetText("Diff: ${short(status.base.title)}", line("Looking for changes…"), AllIcons.Actions.Diff)
                is Resolution.Missing -> WidgetText("Diff: ${short(status.base.title)}", line(resolution.reason), AllIcons.General.Warning)
                is Resolution.Found -> {
                    val files = StringUtil.pluralize("file", status.changedFiles)
                    val paused = if (status.isPaused) " Waiting for the rebase to finish." else ""
                    WidgetText(
                        "Diff: ${short(resolution.label)}",
                        line("${resolution.reason} ${status.changedFiles} $files.$paused"),
                        AllIcons.Actions.Diff,
                    )
                }
            }
        }

        // The end of a branch name says more than the start: feature/abc-123/the-real-name.
        private fun short(name: String): String = StringUtil.shortenTextWithEllipsis(name, MAX_LENGTH, MAX_LENGTH * 2 / 3, true)
    }
}

class DiffBaseWidget(private val project: Project, private val scope: CoroutineScope) : CustomStatusBarWidget {
    private val panel = TextPanel.WithIconAndArrows()

    override fun ID(): String = DiffBaseWidgetFactory.ID

    override fun getComponent(): JComponent = panel

    override fun install(statusBar: StatusBar) {
        panel.border = JBUI.CurrentTheme.StatusBar.Widget.border()
        object : ClickListener() {
            override fun onClick(event: MouseEvent, clickCount: Int): Boolean {
                openSwitcher()
                return true
            }
        }.installOn(panel, true)
        val connection = project.messageBus.connect(this)
        connection.subscribe(DiffBaseListener.TOPIC, DiffBaseListener { show() })
        // A checkout can lead to a branch with another base, or none.
        connection.subscribe(GitRepository.GIT_REPO_CHANGE, GitRepositoryChangeListener {
            scope.launch(Dispatchers.EDT + ModalityState.any().asContextElement()) { show() }
        })
        connection.subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
            override fun selectionChanged(event: FileEditorManagerEvent) = show()
        })
        show()
    }

    private fun show() {
        if (project.isDisposed) return
        val service = DiffBaseService.getInstance(project)
        val repository = service.currentRepository()
        val showRoot = GitRepositoryManager.getInstance(project).repositories.size > 1
        val text = WidgetText.of(repository?.let(service::status), repository?.root?.name.orEmpty(), showRoot)
        panel.text = text.text
        panel.icon = text.icon
        panel.toolTipText = HtmlBuilder().append(HtmlChunk.text(text.tooltip)).wrapWithHtmlBody().toString()
    }

    private fun openSwitcher() {
        val repository = DiffBaseService.getInstance(project).currentRepository() ?: return
        BaseSwitcher.open(project, repository) { popup ->
            if (panel.isShowing) popup.show(RelativePoint(panel, Point(0, -popup.content.preferredSize.height)))
            else popup.showCenteredInCurrentWindow(project)
        }
    }
}
