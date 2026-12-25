package nz.adjmunro.toolbelt.diffbase

import com.intellij.icons.AllIcons
import com.intellij.ide.projectView.NodeSortOrder
import com.intellij.ide.projectView.NodeSortSettings
import com.intellij.ide.projectView.PresentationData
import com.intellij.ide.projectView.ProjectViewNode
import com.intellij.ide.projectView.ViewSettings
import com.intellij.ide.util.treeView.AbstractTreeNode
import com.intellij.openapi.application.EDT
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.text.StringUtilRt
import com.intellij.openapi.vcs.impl.ContentRevisionCache
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.StatusBar
import com.intellij.testFramework.BinaryLightVirtualFile
import com.intellij.testFramework.LightVirtualFile
import com.intellij.vcsUtil.VcsUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Something the base has and the disk doesn't. */
sealed class GhostNode<T : Any>(project: Project, value: T, settings: ViewSettings) : ProjectViewNode<T>(project, value, settings) {
    override fun contains(file: VirtualFile): Boolean = false

    // This and the weights below are those of the platform's own nodes, which keeps the ghosts in order among them.
    override fun getWeight(): Int = 20

    companion object {
        /** Nodes for [entries], which are all somewhere under [folder]. A chain of folders becomes one node. */
        fun build(
            project: Project,
            settings: ViewSettings,
            folder: String,
            entries: List<TreeChanges.Entry>,
            separator: String,
            showFolder: Boolean = false,
        ): List<AbstractTreeNode<*>> {
            val (files, nested) = entries.partition { it.path.substringBeforeLast('/') == folder }
            val folders = nested.groupBy { it.path.removePrefix("$folder/").substringBefore('/') }.map { (name, inside) ->
                val path = inside.map { it.path.substringBeforeLast('/') }.reduce(::commonFolder)
                val label = path.removePrefix("$folder/").ifEmpty { name }.replace("/", separator)
                GhostFolderNode(project, path, settings, label, inside, separator)
            }
            return folders + files.map { GhostFileNode(project, it, settings, showFolder) }
        }

        private fun commonFolder(one: String, other: String): String =
            one.split('/').zip(other.split('/')).takeWhile { (a, b) -> a == b }.joinToString("/") { it.first }
    }
}

class GhostFolderNode(
    project: Project,
    path: String,
    settings: ViewSettings,
    private val label: String,
    private val entries: List<TreeChanges.Entry>,
    private val separator: String,
) : GhostNode<String>(project, path, settings) {
    override fun getChildren(): Collection<AbstractTreeNode<*>> = build(project!!, settings, value, entries, separator)

    override fun update(presentation: PresentationData) {
        presentation.presentableText = label
        presentation.setIcon(AllIcons.Nodes.Folder)
        presentation.forcedTextForeground = DiffColors.treeColor(DiffColors.DELETED_FILE)
        presentation.tooltip = "Every file in this folder was deleted"
    }

    override fun getSortOrder(settings: NodeSortSettings): NodeSortOrder =
        if (settings.isFoldersAlwaysOnTop) NodeSortOrder.FOLDER else super.getSortOrder(settings)

    override fun getTypeSortWeight(sortByType: Boolean): Int = 3
}

/** [showFolder] tells `values/strings.xml` from `values-de/strings.xml` where a view puts both in one node. */
class GhostFileNode(project: Project, entry: TreeChanges.Entry, settings: ViewSettings, private val showFolder: Boolean) :
    GhostNode<TreeChanges.Entry>(project, entry, settings) {

    private val fileName: String get() = value.path.substringAfterLast('/')

    override fun getChildren(): Collection<AbstractTreeNode<*>> = emptyList()

    override fun isAlwaysLeaf(): Boolean = true

    override fun update(presentation: PresentationData) {
        presentation.presentableText = fileName
        if (showFolder) presentation.locationString = value.path.substringBeforeLast('/').substringAfterLast('/')
        presentation.setIcon(FileTypeManager.getInstance().getFileTypeByFileName(fileName).icon)
        presentation.forcedTextForeground = DiffColors.treeColor(DiffColors.DELETED_FILE)
        presentation.tooltip = "Deleted. Double-click to read the version in the base."
    }

    override fun getTypeSortWeight(sortByType: Boolean): Int = 20

    override fun canNavigate(): Boolean = true

    override fun canNavigateToSource(): Boolean = true

    override fun navigate(requestFocus: Boolean) {
        BaseVersion.open(project ?: return, value ?: return, requestFocus)
    }
}

object BaseVersion {
    /** Shows a file as the base has it, read-only. */
    fun open(project: Project, entry: TreeChanges.Entry, requestFocus: Boolean) {
        DiffBaseService.getInstance(project).scope.launch(Dispatchers.IO) {
            val file = load(project, entry)
            withContext(Dispatchers.EDT) {
                if (file != null) FileEditorManager.getInstance(project).openFile(file, requestFocus)
                else StatusBar.Info.set("The old version of ${entry.path.substringAfterLast('/')} is not on this machine", project)
            }
        }
    }

    private fun load(project: Project, entry: TreeChanges.Entry): VirtualFile? {
        val root = LocalFileSystem.getInstance().findFileByPath(entry.root) ?: return null
        val path = entry.file.basePath ?: return null
        val bytes = GitCli(project, root).content(entry.commit, path) ?: return null
        val name = path.substringAfterLast('/')
        val type = FileTypeManager.getInstance().getFileTypeByFileName(name)
        // The real file is on a server. The pointer at least says how large it is.
        if (GitLfs.isPointer(bytes)) return BaseVersionFile(entry, name, PlainTextFileType.INSTANCE, bytes.decodeToString())
        if (type.isBinary) return BinaryLightVirtualFile(name, type, bytes).apply { isWritable = false }
        val text = ContentRevisionCache.getAsString(bytes, VcsUtil.getFilePath(entry.path, false), null).orEmpty()
        return BaseVersionFile(entry, name, type, StringUtilRt.convertLineSeparators(text))
    }
}

/** Two of these for the same version are equal, so opening it again goes to the tab that is there. */
class BaseVersionFile(private val entry: TreeChanges.Entry, name: String, type: FileType, text: String) :
    LightVirtualFile(name, type, text) {

    init {
        isWritable = false
    }

    override fun getPresentableName(): String = "$name (deleted, ${entry.commit.take(Base.SHORT_HASH)})"

    override fun equals(other: Any?): Boolean = other is BaseVersionFile && other.entry == entry

    override fun hashCode(): Int = entry.hashCode()
}
