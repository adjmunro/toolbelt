package nz.adjmunro.toolbelt.palette

import com.intellij.util.xmlb.annotations.Attribute
import com.intellij.util.xmlb.annotations.Tag
import com.intellij.util.xmlb.annotations.XCollection

internal enum class Side {
    LEFT, RIGHT, TOP, BOTTOM;

    /** Whether something on this side sits above or below, rather than next to it. */
    val isVertical: Boolean get() = this == TOP || this == BOTTOM
    val isFirst: Boolean get() = this == LEFT || this == TOP
}

/**
 * What a tab shows: either a cell with one tool window, or a split of two nodes. A tree never holds a tool window twice.
 *
 * One class for both, because the serialiser can't tell subclasses apart in a list.
 */
@Tag("node")
internal data class Node(
    /** The tool window of a cell. Empty for a split. */
    @JvmField @field:Attribute val id: String = "",
    /** A hidden tool window keeps its cell, so it comes back to the same place. */
    @JvmField @field:Attribute val visible: Boolean = true,
    /** One above the other. */
    @JvmField @field:Attribute val down: Boolean = false,
    /** The first part's share of the space. */
    @JvmField @field:Attribute val share: Float = 0.5f,
    @JvmField @field:XCollection(style = XCollection.Style.v2) val parts: List<Node> = emptyList(),
) {
    val isCell: Boolean get() = parts.isEmpty()
}

internal fun split(first: Node, second: Node, down: Boolean = false, share: Float = 0.5f): Node = Node(down = down, share = share, parts = listOf(first, second))

internal val Node?.cells: List<Node>
    get() = when {
        this == null -> emptyList()
        isCell -> listOf(this)
        else -> parts.flatMap { it.cells }
    }

internal fun Node?.cell(id: String): Node? = cells.firstOrNull { it.id == id }

/** The tree with only the cells that [keep] accepts. What is left takes over the space. */
internal fun Node.only(keep: (Node) -> Boolean): Node? {
    if (isCell) return takeIf(keep)
    val left = parts.mapNotNull { it.only(keep) }
    return if (left.size == 2) copy(parts = left) else left.singleOrNull()
}

internal fun Node.without(ids: Collection<String>): Node? = only { it.id !in ids }

internal fun Node.withVisible(id: String, visible: Boolean): Node = replace(id) { it.copy(visible = visible) }

private fun Node.replace(id: String, change: (Node) -> Node): Node = when {
    !isCell -> copy(parts = parts.map { it.replace(id, change) })
    this.id == id -> change(this)
    else -> this
}

/** Puts [other] next to the cell of [beside], or next to the whole tree. [share] is the part of the space it gets. */
internal fun Node.join(other: Node, side: Side, beside: String? = null, share: Float = 0.5f): Node {
    fun next(to: Node) = if (side.isFirst) split(other, to, side.isVertical, share) else split(to, other, side.isVertical, 1 - share)
    return if (beside == null || cell(beside) == null) next(this) else replace(beside, ::next)
}

/** Next to the largest cell in a window of [width] by [height], on the longer side, so that cells stay a useful size. */
internal fun Node?.withAdded(id: String, width: Int = 3, height: Int = 2): Node {
    if (this == null) return Node(id)
    val shown = only { it.visible } ?: return join(Node(id), Side.RIGHT)
    val largest = shown.sizes(width.toFloat(), height.toFloat()).maxBy { it.width * it.height }
    return join(Node(id), if (largest.width >= largest.height) Side.RIGHT else Side.BOTTOM, largest.id)
}

private class Size(val id: String, val width: Float, val height: Float)

private fun Node.sizes(width: Float, height: Float): List<Size> = when {
    isCell -> listOf(Size(id, width, height))
    down -> parts[0].sizes(width, height * share) + parts[1].sizes(width, height * (1 - share))
    else -> parts[0].sizes(width * share, height) + parts[1].sizes(width * (1 - share), height)
}

/** [path] leads to a split: 0 for the first part, 1 for the second. */
internal fun Node.withShare(path: List<Int>, share: Float): Node = when {
    isCell -> this
    path.isEmpty() -> copy(share = share)
    else -> copy(parts = parts.mapIndexed { i, part -> if (i == path.first()) part.withShare(path.drop(1), share) else part })
}

/** The same for two trees with the same tool windows in the same arrangement, whatever their sizes and what is hidden. */
internal fun Node.shape(): Node = if (isCell) Node(id) else Node(down = down, parts = parts.map { it.shape() })

/** The file can be edited by hand, and each tool window must turn up at most once with some space to itself. */
internal fun Node.repaired(seen: MutableSet<String> = mutableSetOf()): Node? = when {
    isCell -> takeIf { id.isNotEmpty() && seen.add(id) }?.copy(down = false, share = 0.5f)
    else -> {
        val good = parts.mapNotNull { it.repaired(seen) }
        val share = if (share.isNaN()) 0.5f else share.coerceIn(0.05f, 0.95f)
        good.reduceOrNull { first, second -> split(first, second, down, share) }
    }
}
