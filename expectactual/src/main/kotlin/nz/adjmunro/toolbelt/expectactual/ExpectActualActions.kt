package nz.adjmunro.toolbelt.expectactual

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.smartReadAction
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.DumbAwareAction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import java.awt.datatransfer.StringSelection

/** An action of the tool window. Keymap can give it a shortcut, which works while the window has the focus. */
internal abstract class PanelAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.EDT

    override fun update(e: AnActionEvent) {
        val panel = e.getData(ExpectActualPanel.PANEL)
        e.presentation.isVisible = panel != null
        e.presentation.isEnabled = panel != null && isEnabled(panel)
    }

    override fun actionPerformed(e: AnActionEvent) {
        e.getData(ExpectActualPanel.PANEL)?.let(::perform)
    }

    protected open fun isEnabled(panel: ExpectActualPanel): Boolean = true
    protected abstract fun perform(panel: ExpectActualPanel)
}

internal class CopyMarkdownAction : PanelAction() {
    override fun isEnabled(panel: ExpectActualPanel) = panel.hasRows()
    override fun perform(panel: ExpectActualPanel) = CopyPasteManager.getInstance().setContents(StringSelection(panel.markdown()))
}

internal class RefreshAction : PanelAction() {
    override fun perform(panel: ExpectActualPanel) = panel.model.refresh()
}

internal class OpenDeclarationAction : PanelAction() {
    override fun isEnabled(panel: ExpectActualPanel) = panel.selectedRows.isNotEmpty()
    override fun perform(panel: ExpectActualPanel) = panel.openSelected()
}

/** The inspection's fix, for every selected row at once. */
internal class CreateActualsAction : PanelAction() {
    // A missing member goes into a class that exists. The IDE has a fix for that on the class itself.
    override fun isEnabled(panel: ExpectActualPanel) = panel.selectedRows.any { it.isMissing && it.owner == null }

    override fun perform(panel: ExpectActualPanel) {
        val project = panel.model.project
        val pointers = panel.selectedRows.filter { it.isMissing && it.owner == null }.map { it.declaration }
        val creator = ActualCreator(project)
        panel.launch {
            val plans = smartReadAction(project) { creator.plan(pointers.mapNotNull { it.element as? KtNamedDeclaration }) }
            withContext(Dispatchers.EDT) { creator.create(plans) }
        }
    }
}
