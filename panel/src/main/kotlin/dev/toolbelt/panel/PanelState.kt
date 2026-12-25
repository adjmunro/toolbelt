package dev.toolbelt.panel

import com.intellij.openapi.wm.ToolWindowType
import com.intellij.openapi.wm.WINDOW_INFO_DEFAULT_TOOL_WINDOW_PANE_ID
import com.intellij.util.xmlb.annotations.Attribute
import com.intellij.util.xmlb.annotations.OptionTag
import com.intellij.util.xmlb.annotations.Tag
import com.intellij.util.xmlb.annotations.XCollection

// What is saved. Every field needs its annotation: the serialiser skips final fields without one.

/** The IDE calls these anchors. The new UI has no TOP. */
internal enum class Side { LEFT, RIGHT, BOTTOM, TOP }

/** A side holds two tool windows at once: the main one and the split one. */
internal data class Spot(val side: Side, val split: Boolean)

/** A tool window's place in one tab. */
@Tag("seat")
internal data class Seat(
    @JvmField @field:Attribute val id: String = "",
    @JvmField @field:Attribute val side: Side = Side.LEFT,
    @JvmField @field:Attribute val split: Boolean = false,
    @JvmField @field:Attribute val order: Int = 0,
    /** False if only its button shows. Stays true while the IDE has no such tool window, so it shows when it turns up. */
    @JvmField @field:Attribute val visible: Boolean = true,
) {
    val spot: Spot get() = Spot(side, split)
}

/**
 * How a tab divides the window. A side has a share of the window's width or height, and the two tool windows on it
 * divide the side. Kept as fractions, so a tab looks the same in a window of another size.
 */
@Tag("shares")
internal data class Shares(
    @JvmField @field:Attribute val left: Float = 0.5f,
    @JvmField @field:Attribute val right: Float = 0.5f,
    @JvmField @field:Attribute val bottom: Float = 0.5f,
    @JvmField @field:Attribute val top: Float = 0.5f,
    @JvmField @field:Attribute val leftSplit: Float = 0.5f,
    @JvmField @field:Attribute val rightSplit: Float = 0.5f,
    @JvmField @field:Attribute val bottomSplit: Float = 0.5f,
    @JvmField @field:Attribute val topSplit: Float = 0.5f,
) {
    fun of(side: Side): Float = when (side) {
        Side.LEFT -> left
        Side.RIGHT -> right
        Side.BOTTOM -> bottom
        Side.TOP -> top
    }.sane()

    /** The part of [side] that goes to its main tool window. */
    fun splitOf(side: Side): Float = when (side) {
        Side.LEFT -> leftSplit
        Side.RIGHT -> rightSplit
        Side.BOTTOM -> bottomSplit
        Side.TOP -> topSplit
    }.sane()

    fun with(side: Side, share: Float): Shares = when (side) {
        Side.LEFT -> copy(left = share)
        Side.RIGHT -> copy(right = share)
        Side.BOTTOM -> copy(bottom = share)
        Side.TOP -> copy(top = share)
    }

    fun withSplit(side: Side, share: Float): Shares = when (side) {
        Side.LEFT -> copy(leftSplit = share)
        Side.RIGHT -> copy(rightSplit = share)
        Side.BOTTOM -> copy(bottomSplit = share)
        Side.TOP -> copy(topSplit = share)
    }

    // The file can be edited by hand, and a tool window squeezed to nothing is as good as lost.
    private fun Float.sane(): Float = if (isNaN()) 0.5f else coerceIn(0.05f, 0.95f)
}

@Tag("tab")
internal data class PanelTab(
    @JvmField @field:Attribute val name: String = "",
    @JvmField @field:XCollection(style = XCollection.Style.v2) val seats: List<Seat> = emptyList(),
    @JvmField @field:OptionTag val shares: Shares = Shares(),
) {
    fun seat(id: String): Seat? = seats.firstOrNull { it.id == id }
}

/** Where a tool window lives outside the panel, with everything that moving it into the panel changes. */
@Tag("home")
internal data class Home(
    @JvmField @field:Attribute val id: String = "",
    @JvmField @field:Attribute val pane: String = WINDOW_INFO_DEFAULT_TOOL_WINDOW_PANE_ID,
    @JvmField @field:Attribute val side: Side = Side.LEFT,
    @JvmField @field:Attribute val split: Boolean = false,
    @JvmField @field:Attribute val order: Int = -1,
    @JvmField @field:Attribute val weight: Float = 0.33f,
    @JvmField @field:Attribute val sideWeight: Float = 0.5f,
    @JvmField @field:Attribute val type: ToolWindowType = ToolWindowType.DOCKED,
    @JvmField @field:Attribute val internalType: ToolWindowType = ToolWindowType.DOCKED,
    @JvmField @field:Attribute val autoHide: Boolean = false,
    @JvmField @field:Attribute val button: Boolean = true,
) {
    val spot: Spot get() = Spot(side, split)
}

/**
 * [homes] has an entry for each tool window that is in the panel now, and is written along with the IDE's own layout.
 * So after a crash the two agree on what has to go back where.
 */
internal data class PanelState(
    @JvmField @field:OptionTag val open: Boolean = false,
    @JvmField @field:OptionTag val selected: Int = 0,
    @JvmField @field:XCollection(style = XCollection.Style.v2) val tabs: List<PanelTab> = emptyList(),
    @JvmField @field:XCollection(style = XCollection.Style.v2) val homes: List<Home> = emptyList(),
) {
    val current: PanelTab? get() = tabs.getOrNull(selected)

    fun home(id: String): Home? = homes.firstOrNull { it.id == id }

    fun holds(id: String): Boolean = tabs.any { it.seat(id) != null }
}
