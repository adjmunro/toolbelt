package nz.adjmunro.toolbelt.verticalmap

import com.intellij.codeInsight.hint.HintManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.PlatformDataKeys
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.ide.progress.withBackgroundProgress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.datatransfer.StringSelection

/**
 * Draws the map of what the caret is in, and puts it on the clipboard as text. Works during indexing, as the search waits for
 * that. In the menu of the tool window it takes the map that is there.
 */
internal class CopyVerticalMapAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val isInToolWindow = e.isOnMap()
        e.presentation.isVisible = isInToolWindow || canStart(e)
        e.presentation.isEnabled = if (isInToolWindow) panel(e)?.map != null else canStart(e)
    }

    override fun actionPerformed(e: AnActionEvent) {
        if (e.isOnMap()) {
            panel(e)?.map?.let { CopyPasteManager.getInstance().setContents(StringSelection(it.asText())) }
            return
        }
        if (!canStart(e)) return
        val project = e.project ?: return
        val editor = e.getData(CommonDataKeys.EDITOR) ?: return
        val file = e.getData(CommonDataKeys.VIRTUAL_FILE) ?: return
        project.service<MapCopier>().copy(editor, file, editor.caretModel.offset)
    }

    private fun AnActionEvent.isOnMap() = VerticalMapFeature.isEnabled &&
        (getData(VerticalMapPanel.PANEL) != null || getData(PlatformDataKeys.TOOL_WINDOW)?.id == VerticalMapToolWindowFactory.ID)
}

@Service(Service.Level.PROJECT)
internal class MapCopier(private val project: Project, private val scope: CoroutineScope) {
    fun copy(editor: Editor, file: VirtualFile, offset: Int): Job = scope.launch {
        val map = withBackgroundProgress(project, "Drawing the vertical map", cancellable = true) { Start.at(project, file, offset)?.find()?.let { (at, corrected) -> verticalMap(project, at, corrected) } }
        withContext(Dispatchers.EDT) {
            if (map != null) CopyPasteManager.getInstance().setContents(StringSelection(map.asText()))
            if (editor.isDisposed) return@withContext
            if (map == null) {
                HintManager.getInstance().showErrorHint(editor, NOTHING_AT_CARET)
            } else {
                HintManager.getInstance().showInformationHint(editor, "Copied the vertical map of ${map.start.substringAfterLast('.')}, with ${map.boxes.size} boxes")
            }
        }
    }
}
