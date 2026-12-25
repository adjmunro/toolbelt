package nz.adjmunro.toolbelt.diffbase

import com.android.tools.idea.navigator.nodes.FileGroupNode
import com.android.tools.idea.navigator.nodes.FolderGroupNode
import com.intellij.ide.projectView.PresentationData
import com.intellij.ide.projectView.ProjectView
import com.intellij.ide.projectView.ProjectViewNode
import com.intellij.ide.projectView.ProjectViewNodeDecorator
import com.intellij.ide.projectView.TreeStructureProvider
import com.intellij.ide.projectView.ViewSettings
import com.intellij.ide.projectView.impl.nodes.ProjectViewModuleNode
import com.intellij.ide.projectView.impl.nodes.PsiDirectoryNode
import com.intellij.ide.projectView.impl.nodes.PsiFileNode
import com.intellij.ide.util.treeView.AbstractTreeNode
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.editor.colors.ColorKey
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.vcs.FileStatus
import com.intellij.openapi.vcs.FileStatusManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.SmartPsiElementPointer
import com.intellij.psi.util.PsiUtilCore
import com.intellij.util.ui.UIUtil

object ProjectTree {
    /** Rebuilds the nodes of every view that has been open, so switching between them shows the same. */
    fun refresh(project: Project) {
        val view = project.serviceIfCreated<ProjectView>() ?: return
        for (id in view.paneIds) {
            val pane = view.getProjectViewPaneById(id) ?: continue
            if (pane.tree != null) pane.updateFromRoot(false)
        }
    }

    /** The colour for a file or folder on disk, or null to leave it as it is. */
    fun color(changes: TreeChanges, file: VirtualFile): ColorKey? = when {
        // A submodule is a folder that can itself be in the list.
        file.isDirectory -> DiffColors.CHANGED_FOLDER.takeIf { changes.hasChangesUnder(file.path) || changes[file.path] != null }
        else -> when (changes[file.path]?.file?.state) {
            FileState.ADDED -> DiffColors.NEW_FILE
            FileState.CHANGED -> DiffColors.CHANGED_FILE
            else -> null
        }
    }

    /** The folders a node stands for, by path. Android's "java" and "res" nodes stand for several. */
    fun folders(node: AbstractTreeNode<*>): List<String> = foldersOnDisk(node).map { it.composed }

    private fun foldersOnDisk(node: AbstractTreeNode<*>): List<String> = when (node) {
        is PsiDirectoryNode -> listOfNotNull(node.virtualFile?.path)
        is PsiFileNode, is FileGroupNode -> emptyList()
        is FolderGroupNode -> node.folders.filterNotNull().map { it.virtualFile.path }
        else -> emptyList()
    }
}

/**
 * Colours files and folders in every view whose nodes stand for one of them.
 *
 * The plugin verifier reports a deprecated `decorate` here. The compiler generates that one for the
 * interface's default method, and nothing in this class calls it.
 */
class DiffBaseNodeDecorator : ProjectViewNodeDecorator, DumbAware {
    override fun decorate(node: ProjectViewNode<*>, data: PresentationData) {
        val project = node.project ?: return
        val service = DiffBaseService.ifActive(project) ?: return
        if (!DiffBaseSettings.getInstance().state.treeColours) return
        val file = file(node) ?: return
        val key = ProjectTree.color(service.changes, file)
        when {
            key != null -> data.forcedTextForeground = DiffColors.treeColor(key)
            // Otherwise the IDE falls back to its own colour, which says "changed" about another base.
            service.isComparing(file) && hasOwnColor(project, file) -> data.forcedTextForeground = UIUtil.getTreeForeground()
        }
    }

    /** A file with a single class in it shows as that class, and such a node doesn't say which file it is. */
    private fun file(node: ProjectViewNode<*>): VirtualFile? =
        node.virtualFile ?: (node.equalityObject as? SmartPsiElementPointer<*>)?.virtualFile ?: PsiUtilCore.getVirtualFile(node.value as? PsiElement)

    private fun hasOwnColor(project: Project, file: VirtualFile): Boolean {
        val statuses = FileStatusManager.getInstance(project)
        val status = if (file.isDirectory) statuses.getRecursiveStatus(file) else statuses.getStatus(file)
        return status != FileStatus.NOT_CHANGED && status != FileStatus.IGNORED
    }
}

/**
 * Adds deleted files to the tree, and colours the nodes that stand for several folders.
 *
 * Android Studio wraps every provider for its Android view in one that is not dumb-aware, so there the
 * deleted files are missing while the IDE indexes. They come back with the next refresh.
 */
class DiffBaseTreeStructureProvider(private val project: Project) : TreeStructureProvider, DumbAware {
    override fun modify(
        parent: AbstractTreeNode<*>,
        children: Collection<AbstractTreeNode<*>>,
        settings: ViewSettings?,
    ): Collection<AbstractTreeNode<*>> {
        val changes = DiffBaseService.ifActive(project)?.changes ?: return children
        val options = DiffBaseSettings.getInstance().state
        if (options.treeColours) children.forEach { tintGroup(it, changes) }
        if (!options.ghostFiles || changes.deleted.isEmpty() || parent is GhostNode) return children

        val shown = children.flatMap(ProjectTree::folders)
        val folders = ProjectTree.folders(parent)
        val ghosts = folders.filter(changes::hasChangesUnder).flatMap { folder ->
            // A folder with a node of its own takes care of what is in it.
            val nested = shown.filter { it.startsWith("$folder/") }
            val entries = changes.deleted.filter { entry ->
                entry.path.startsWith("$folder/") && nested.none { entry.path.startsWith("$it/") }
            }
            val file = LocalFileSystem.getInstance().findFileByPath(folder)
            val separator = if (file != null && ProjectFileIndex.getInstance(project).isInSource(file)) "." else "/"
            GhostNode.build(project, settings ?: ViewSettings.DEFAULT, folder, entries, separator, folders.size > 1)
        }
        return if (ghosts.isEmpty()) children else children + ghosts
    }

    /**
     * The Android view's modules, "java", "res" and the like never ask the decorators. A new node uses
     * what is set on its presentation now as the fallback for everything it doesn't set itself.
     */
    private fun tintGroup(node: AbstractTreeNode<*>, changes: TreeChanges) {
        val hasChanges = when (node) {
            is PsiDirectoryNode, is PsiFileNode, is GhostNode -> false
            is FileGroupNode -> node.files.any { file -> file.virtualFile?.let { changes[it.path] } != null }
            is FolderGroupNode -> ProjectTree.folders(node).any(changes::hasChangesUnder)
            is ProjectViewModuleNode -> node.value?.takeIf { !it.isDisposed }
                ?.let { module -> ModuleRootManager.getInstance(module).contentRoots.any { changes.hasChangesUnder(it.path) } } == true
            else -> false
        }
        if (hasChanges) node.presentation.forcedTextForeground = DiffColors.treeColor(DiffColors.CHANGED_FOLDER)
    }
}
