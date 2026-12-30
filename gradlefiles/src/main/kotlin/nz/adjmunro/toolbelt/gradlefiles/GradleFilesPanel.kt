package nz.adjmunro.toolbelt.gradlefiles

import com.intellij.ide.CopyPasteDelegator
import com.intellij.ide.projectView.impl.ProjectViewState
import com.intellij.ide.ui.UISettings
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataKey
import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys
import com.intellij.openapi.actionSystem.PlatformDataKeys
import com.intellij.openapi.actionSystem.UiDataProvider
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerEvent
import com.intellij.openapi.fileEditor.FileEditorManagerKeys
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vcs.FileStatusListener
import com.intellij.openapi.vcs.FileStatusManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.pom.Navigatable
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.ui.AutoScrollToSourceHandler
import com.intellij.ui.PopupHandler
import com.intellij.ui.ScrollPaneFactory
import com.intellij.ui.TreeUIHelper
import com.intellij.ui.components.JBPanel
import com.intellij.util.EditSourceOnDoubleClickHandler
import com.intellij.util.EditSourceOnEnterKeyHandler
import com.intellij.util.ui.UIUtil
import com.intellij.util.ui.launchOnShow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import nz.adjmunro.toolbelt.gradlemodel.GradleChanges
import java.awt.BorderLayout
import java.awt.Component
import java.awt.KeyboardFocusManager
import java.awt.Point
import java.beans.PropertyChangeListener
import javax.swing.JViewport
import javax.swing.SwingUtilities
import kotlin.time.Duration.Companion.milliseconds

/** The tool window. It reads the files while it is on screen, and does nothing while it is hidden. */
internal class GradleFilesPanel(
    private val project: Project,
    makeList: (Project, GradleRows) -> GradleFilesList = ::GradleFilesList,
) : JBPanel<GradleFilesPanel>(BorderLayout()), UiDataProvider, Disposable {
    private val rows = GradleRows()
    val list = makeList(project, rows)
    private val copyPaste = CopyPasteDelegator(project, list)
    private var builds: List<BuildFiles>? = null

    /** Waits for more changes. A branch switch or a sync comes as many of them. */
    internal var beforeUpdate: suspend () -> Unit = { delay(300.milliseconds) }

    /** Set while this moves the selection itself, which must not open a file. */
    private var isSelecting = false

    private val openWithOneClick = object : AutoScrollToSourceHandler() {
        // As in the Project view, where a preview tab opens with a single click too.
        override fun isAutoScrollMode(): Boolean =
            !isSelecting && (project.service<ProjectViewState>().autoscrollToSource || UISettings.getInstance().openInPreviewTabIfPossible)

        // Only for a toggle of its own, which there isn't.
        override fun setAutoScrollMode(state: Boolean) = Unit
    }

    /** The list had the focus, and no editor has had it since. */
    private var wasBrowsing = false

    /** Back to the file in the editor once the user is. A menu or a dialog in between is still part of browsing. */
    private val focusListener = PropertyChangeListener { event ->
        val owner = event.newValue as? Component ?: return@PropertyChangeListener
        if (owner == list) {
            wasBrowsing = true
        } else if (wasBrowsing && FileEditorManager.getInstance(project).selectedEditors.any { SwingUtilities.isDescendingFrom(owner, it.component) }) {
            wasBrowsing = false
            editedFile()?.let(::follow)
        }
    }

    init {
        list.emptyText.text = "Reading the Gradle files"
        TreeUIHelper.getInstance().installListSpeedSearch(list) { it.file.searchText }
        EditSourceOnDoubleClickHandler.install(list)
        EditSourceOnEnterKeyHandler.install(list)
        openWithOneClick.install(list)
        PopupHandler.installPopupMenu(list, "nz.adjmunro.toolbelt.gradlefiles.Popup", "ToolbeltGradleFilesPopup")
        // What makes a single click use a preview tab, if the user has them.
        putClientProperty(FileEditorManagerKeys.OPEN_IN_PREVIEW_TAB, true)
        add(ScrollPaneFactory.createScrollPane(list, true), BorderLayout.CENTER)

        project.messageBus.connect(this).subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
            override fun selectionChanged(event: FileEditorManagerEvent) {
                // With the focus in the list, the user is looking for something else.
                if (UIUtil.isShowing(list) && !list.hasFocus()) event.newFile?.let(::follow)
            }
        })
        ApplicationManager.getApplication().messageBus.connect(this).subscribe(FollowEditorListener.TOPIC, FollowEditorListener { on ->
            if (on) editedFile()?.let(::follow)
        })
        val focus = KeyboardFocusManager.getCurrentKeyboardFocusManager()
        focus.addPropertyChangeListener(FOCUS_OWNER, focusListener)
        Disposer.register(this) { focus.removePropertyChangeListener(FOCUS_OWNER, focusListener) }
        FileStatusManager.getInstance(project).addFileStatusListener(object : FileStatusListener {
            override fun fileStatusesChanged() = list.repaint()
            override fun fileStatusChanged(virtualFile: VirtualFile) = list.repaint()
        }, this)
    }

    fun start() {
        launchOnShow("Toolbelt Gradle files") {
            // Files and actions need more than the UI dispatcher this starts on.
            withContext(Dispatchers.EDT) { editedFile()?.let(::follow) }
            val files = GradleFiles.getInstance(project)
            var isFirst = true
            GradleChanges.getInstance(project).changes.collect {
                // The first list can't wait.
                if (!isFirst) beforeUpdate()
                isFirst = false
                val read = withContext(Dispatchers.Default) { files.read() }
                withContext(Dispatchers.EDT) { show(read) }
            }
        }
    }

    /** Puts [newBuilds] in the list, with the same rows selected and in the same place as before. */
    fun show(newBuilds: List<BuildFiles>) {
        if (newBuilds == builds) return
        val before = rows.rows
        val selected = list.selectedValuesList.map { it.file }
        val top = list.visibleRect.y
        // Hold on to the first row in sight that is still there.
        val anchor = (list.firstVisibleIndex.coerceAtLeast(0) until before.size).firstNotNullOfOrNull { index ->
            rowOf(before[index].file, newBuilds).takeIf { it >= 0 }?.let { it to top - list.getCellBounds(index, index).y }
        }

        builds = newBuilds
        isSelecting = true
        try {
            rows.set(newBuilds)
            list.selectedIndices = selected.map { rowOf(it, newBuilds) }.filter { it >= 0 }.toIntArray()
        } finally {
            isSelecting = false
        }
        list.emptyText.text = "No Gradle files"
        if (anchor != null) {
            // The list has its new height only after a layout.
            validate()
            val y = list.getCellBounds(anchor.first, anchor.first).y + anchor.second
            (list.parent as? JViewport)?.let { it.viewPosition = Point(0, y.coerceIn(0, maxOf(0, list.height - it.height))) }
        }

        // The file you are editing may be one that has only now turned up.
        val edited = editedFile() ?: return
        if (before.none { it.file.file == edited } && !(list.hasFocus() && before.isNotEmpty())) follow(edited)
    }

    private fun rowOf(file: GradleFile, builds: List<BuildFiles>): Int {
        val files = builds.flatMap { it.files }
        return files.indexOfFirst { it.file == file.file }.takeIf { it >= 0 } ?: files.indexOfFirst { it.path == file.path }
    }

    private fun editedFile(): VirtualFile? = FileEditorManager.getInstance(project).selectedFiles.firstOrNull()

    /** Selects the row of [file], if it has one. Scrolls only if that row is out of sight. */
    private fun follow(file: VirtualFile) {
        if (!GradleFilesSettings.getInstance().followEditor) return
        val index = rows.rows.indexOfFirst { it.file.file == file }
        if (index < 0) return
        isSelecting = true
        try {
            if (list.selectedIndices.singleOrNull() != index) list.selectedIndex = index
        } finally {
            isSelecting = false
        }
        list.ensureIndexIsVisible(index)
    }

    override fun uiDataSnapshot(sink: DataSink) {
        sink[CommonDataKeys.PROJECT] = project
        sink[PlatformDataKeys.COPY_PROVIDER] = copyPaste.copyProvider
        val selected = list.selectedValuesList.map { it.file }.filter { it.file.isValid }
        if (selected.isEmpty()) return
        val files = selected.map { it.file }
        sink[SELECTED] = selected
        sink[CommonDataKeys.VIRTUAL_FILE] = files.first()
        sink[CommonDataKeys.VIRTUAL_FILE_ARRAY] = files.toTypedArray()
        sink[CommonDataKeys.NAVIGATABLE_ARRAY] = files.map { OpenFileDescriptor(project, it) }.toTypedArray<Navigatable>()
        sink.lazy(CommonDataKeys.PSI_FILE) { psi(files).firstOrNull() }
        sink.lazy(CommonDataKeys.PSI_ELEMENT) { psi(files).firstOrNull() }
        sink.lazy(PlatformCoreDataKeys.PSI_ELEMENT_ARRAY) { psi(files).toTypedArray() }
    }

    private fun psi(files: List<VirtualFile>): List<PsiFile> =
        files.filter { it.isValid }.mapNotNull(PsiManager.getInstance(project)::findFile)

    override fun dispose() = Unit

    companion object {
        private const val FOCUS_OWNER = "focusOwner"
        val SELECTED: DataKey<List<GradleFile>> = DataKey.create("nz.adjmunro.toolbelt.gradlefiles.selected")
    }
}
