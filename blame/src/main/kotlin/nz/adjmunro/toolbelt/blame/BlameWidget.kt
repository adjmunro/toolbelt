package nz.adjmunro.toolbelt.blame

import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.wm.CustomStatusBarWidget
import com.intellij.openapi.wm.StatusBarWidget
import com.intellij.openapi.wm.StatusBarWidgetFactory
import com.intellij.openapi.wm.impl.status.TextPanel
import com.intellij.openapi.wm.impl.status.widget.StatusBarWidgetSettings
import com.intellij.openapi.wm.impl.status.widget.StatusBarWidgetsManager
import com.intellij.ui.ClickListener
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.awt.event.MouseEvent
import javax.swing.JComponent

/** The IDE lists every factory in the status bar's right-click menu under its display name. */
class BlameWidgetFactory : StatusBarWidgetFactory {
    override fun getId(): String = ID

    override fun getDisplayName(): String = "Git Blame"

    override fun isAvailable(project: Project): Boolean = BlameFeature.isEnabled

    override fun createWidget(project: Project, scope: CoroutineScope): StatusBarWidget = BlameWidget(project, scope)

    companion object {
        const val ID = "nz.adjmunro.toolbelt.blame"
    }
}

/** A custom widget, because a plain text one cannot hide itself when there is nothing to say. */
class BlameWidget(private val project: Project, scope: CoroutineScope) : CustomStatusBarWidget {
    private val shown = project.service<BlameController>().shown
    private val panel = TextPanel(::tooltip)

    init {
        panel.isVisible = false
        object : ClickListener() {
            override fun onClick(event: MouseEvent, clickCount: Int): Boolean {
                val commit = shown.value?.blame as? LineBlame.Committed ?: return false
                showInLog(project, commit)
                return true
            }
        }.installOn(panel, true)
        scope.launch(Dispatchers.EDT) {
            shown.collect {
                panel.text = it?.text
                panel.isVisible = it != null
            }
        }
    }

    override fun ID(): String = BlameWidgetFactory.ID

    override fun getComponent(): JComponent = panel

    private fun tooltip(): String? = when (val blame = shown.value?.blame) {
        is LineBlame.Committed -> "Show commit ${blame.hash.take(8)} in the Git log"
        LineBlame.Uncommitted -> "This line has changes that are not committed"
        else -> null
    }
}

/**
 * Whether the widget is ticked in the status bar's menu. The settings page shows the same switch, so the two
 * can never disagree. StatusBarWidgetSettings is internal API, but it is the only place the IDE keeps this.
 */
object StatusBarSwitch {
    private val factory get() = StatusBarWidgetFactory.EP_NAME.findExtensionOrFail(BlameWidgetFactory::class.java)

    var isOn: Boolean
        get() = StatusBarWidgetSettings.getInstance().isEnabled(factory)
        set(value) {
            if (isOn == value) return
            StatusBarWidgetSettings.getInstance().setEnabled(factory, value)
            for (project in ProjectManager.getInstance().openProjects) {
                project.service<StatusBarWidgetsManager>().updateWidget(factory)
            }
        }
}
