package nz.adjmunro.toolbelt.diffbase

import com.intellij.ide.util.treeView.AbstractTreeNode
import com.intellij.openapi.extensions.ExtensionPointName

/** Knows the nodes that stand for several files or folders. Only the Android plugin has some, and not every IDE has that. */
interface NodeGroups {
    /** The paths of the folders that [node] stands for, or null if it isn't a group of folders. */
    fun folders(node: AbstractTreeNode<*>): List<String>?

    /** The paths of the files that [node] stands for, or null if it isn't a group of files. */
    fun files(node: AbstractTreeNode<*>): List<String>?

    companion object {
        val EP_NAME: ExtensionPointName<NodeGroups> = ExtensionPointName("nz.adjmunro.toolbelt.nodeGroups")
    }
}
