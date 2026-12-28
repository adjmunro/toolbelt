package nz.adjmunro.toolbelt.verticalmap

import com.intellij.codeInsight.hint.HintManager
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.wm.ToolWindowManager
import nz.adjmunro.toolbelt.canvas.Zoom
import nz.adjmunro.toolbelt.canvas.ZoomAction
import nz.adjmunro.toolbelt.verticalmap.picture.Aim
import nz.adjmunro.toolbelt.verticalmap.picture.Folds
import nz.adjmunro.toolbelt.verticalmap.picture.countOf

/** The map the event came from. The buttons at the top of the tool window aren't in it, and neither is a shortcut elsewhere. */
internal fun panel(e: AnActionEvent): VerticalMapPanel? = if (!VerticalMapFeature.isEnabled) null else e.getData(VerticalMapPanel.PANEL)
    ?: e.project?.let(ToolWindowManager::getInstance)?.getToolWindow(VerticalMapToolWindowFactory.ID)?.contentManagerIfCreated
        ?.contents?.firstNotNullOfOrNull { it.component as? VerticalMapPanel }

/** Whether there is a caret in a Kotlin file to start from. */
internal fun canStart(e: AnActionEvent): Boolean = VerticalMapFeature.isEnabled && e.project != null &&
    e.getData(CommonDataKeys.EDITOR) != null && e.getData(CommonDataKeys.VIRTUAL_FILE)?.extension == "kt"

/** Works during indexing, as the search waits for that. */
internal class ShowVerticalMapAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible = canStart(e)
    }

    override fun actionPerformed(e: AnActionEvent) {
        if (!canStart(e)) return
        val project = e.project ?: return
        val editor = e.getData(CommonDataKeys.EDITOR) ?: return
        val file = e.getData(CommonDataKeys.VIRTUAL_FILE) ?: return
        val offset = editor.caretModel.offset
        val toolWindow = ToolWindowManager.getInstance(project).getToolWindow(VerticalMapToolWindowFactory.ID) ?: return
        toolWindow.activate(null)
        VerticalMapToolWindowFactory.panelOf(project)?.draw(file, offset) {
            if (!editor.isDisposed) HintManager.getInstance().showErrorHint(editor, NOTHING_AT_CARET)
        }
    }
}

internal const val NOTHING_AT_CARET = "Put the caret in a function, a property or a class first"

/** Something that a map which is on screen can do. */
internal abstract class MapAction(private val isPossible: (VerticalMapPanel) -> Boolean, private val action: (VerticalMapPanel) -> Unit) : DumbAwareAction() {
    // It asks the map what is selected.
    override fun getActionUpdateThread() = ActionUpdateThread.EDT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabled = panel(e)?.let(isPossible) == true
        e.presentation.isVisible = e.presentation.isEnabled || !e.isFromContextMenu
    }

    override fun actionPerformed(e: AnActionEvent) {
        panel(e)?.let(action)
    }
}

internal class BackAction : MapAction({ it.canGoBack }, { it.go(-1) })

internal class ForwardAction : MapAction({ it.canGoForward }, { it.go(1) })

internal class FitVerticalMapAction : MapAction({ it.map != null }, { it.canvas.fit() })

internal class ZoomOutVerticalMapAction : ZoomAction(Zoom.OUT, { panel(it)?.canvas })

internal class ZoomInVerticalMapAction : ZoomAction(Zoom.IN, { panel(it)?.canvas })

internal class ActualSizeVerticalMapAction : ZoomAction(Zoom.ACTUAL_SIZE, { panel(it)?.canvas })

internal class OpenCodeAction : MapAction({ it.canvas.selectedItem()?.aim is Aim.Code }, { it.openSelected() })

internal class OpenInterfaceAction : MapAction({ it.canOpenInterface }, { it.openInterface() }) {
    override fun update(e: AnActionEvent) {
        super.update(e)
        // Grey during indexing, as it will be there again.
        e.presentation.isVisible = panel(e)?.hasInterface == true || !e.isFromContextMenu
    }
}

/** What a click has opened, the last of it first. */
internal class CloseAgainAction : MapAction({ it.openingOfSelected != null }, { it.closeSelected() }) {
    override fun update(e: AnActionEvent) {
        super.update(e)
        e.presentation.text = when (val opening = panel(e)?.openingOfSelected) {
            is Folds.Opening.OfPart -> "Close ${countOf(opening.part, opening.count).replaceFirst(" s", " S")}"
            is Folds.Opening.OfBoxes -> if (opening.boxes.size == 1) "Close 1 Box" else "Close ${opening.boxes.size} Boxes"
            is Folds.Opening.OfList -> "Show Fewer Functions"
            null -> templateText
        }
    }
}

/** With Hilt and Koin in one app, a class can have a definition in each. */
internal class OpenDefinitionGroup : ActionGroup(), DumbAware {
    init {
        templatePresentation.isPopupGroup = true
    }

    override fun getActionUpdateThread() = ActionUpdateThread.EDT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible = panel(e)?.definitionsOfSelected.orEmpty().isNotEmpty()
    }

    override fun getChildren(e: AnActionEvent?): Array<AnAction> = e?.let(::panel)?.let { panel ->
        panel.definitionsOfSelected.map { link -> DumbAwareAction.create(link.name.split('.').takeLast(2).joinToString(".")) { panel.open(link) } }.toTypedArray()
    } ?: EMPTY_ARRAY
}

internal class StartHereAction : MapAction({ it.startOfSelected != null }, { panel -> panel.startOfSelected?.let { (name, code) -> panel.startFrom(name, code) } })
