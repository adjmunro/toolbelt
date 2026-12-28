package nz.adjmunro.toolbelt.diffbase

import com.android.tools.idea.navigator.nodes.FileGroupNode
import com.android.tools.idea.navigator.nodes.FolderGroupNode
import com.intellij.ide.util.treeView.AbstractTreeNode

/**
 * The Android view's "java", "res" and the like, and its resources with one file for each variant.
 *
 * Only `toolbelt-diffbase-android.xml` may name this class, because its imports don't exist without the Android plugin.
 */
class AndroidNodeGroups : NodeGroups {
    override fun folders(node: AbstractTreeNode<*>): List<String>? =
        (node as? FolderGroupNode)?.folders?.filterNotNull()?.map { it.virtualFile.path }

    override fun files(node: AbstractTreeNode<*>): List<String>? =
        (node as? FileGroupNode)?.files?.mapNotNull { it.virtualFile?.path }
}
