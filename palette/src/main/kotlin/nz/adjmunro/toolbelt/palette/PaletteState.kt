package nz.adjmunro.toolbelt.palette

import com.intellij.openapi.wm.ToolWindowType
import com.intellij.openapi.wm.WINDOW_INFO_DEFAULT_TOOL_WINDOW_PANE_ID
import com.intellij.util.xmlb.annotations.Attribute
import com.intellij.util.xmlb.annotations.OptionTag
import com.intellij.util.xmlb.annotations.Tag
import com.intellij.util.xmlb.annotations.XCollection
import java.awt.Rectangle

// What is saved. Every field needs its annotation: the serialiser skips final fields without one.

@Tag("tab")
internal data class PaletteTab(
    /** Unique in the project, and stays with the tab when it moves to another palette. */
    @JvmField @field:Attribute val id: Int = 0,
    /** Empty until the user names it. Then it goes by the tool windows in it. */
    @JvmField @field:Attribute val name: String = "",
    @JvmField @field:OptionTag val root: Node? = null,
)

@Tag("bounds")
internal data class Bounds(
    @JvmField @field:Attribute val x: Int = 0,
    @JvmField @field:Attribute val y: Int = 0,
    @JvmField @field:Attribute val width: Int = 0,
    @JvmField @field:Attribute val height: Int = 0,
) {
    constructor(from: Rectangle) : this(from.x, from.y, from.width, from.height)

    fun toRectangle(): Rectangle = Rectangle(x, y, width, height)
}

/** One window. A closed one is kept, so that it can be opened again. */
@Tag("palette")
internal data class Palette(
    @JvmField @field:Attribute val id: Int = 0,
    @JvmField @field:Attribute val open: Boolean = true,
    @JvmField @field:Attribute val selected: Int = 0,
    /** The higher, the later it was used. If two show the same tool window, the one used last has it. */
    @JvmField @field:Attribute val used: Int = 0,
    @JvmField @field:XCollection(style = XCollection.Style.v2) val tabs: List<PaletteTab> = emptyList(),
    @JvmField @field:OptionTag val bounds: Bounds? = null,
) {
    val front: PaletteTab? get() = tabs.getOrNull(selected)
}

/** Where a tool window lives outside the palettes, with everything that moving it into one changes. */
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
)

/**
 * [homes] has an entry for each tool window that is in an open palette, and is written along with the IDE's own layout.
 * So after a crash the two agree on what has to go back where.
 */
internal data class PaletteState(
    @JvmField @field:XCollection(style = XCollection.Style.v2) val palettes: List<Palette> = emptyList(),
    @JvmField @field:XCollection(style = XCollection.Style.v2) val homes: List<Home> = emptyList(),
) {
    val open: List<Palette> get() = palettes.filter { it.open }

    /** The open palettes, the one used last first. */
    val recent: List<Palette> get() = open.sortedByDescending { it.used }

    fun palette(id: Int): Palette? = palettes.firstOrNull { it.id == id }
    fun paletteOf(tab: Int): Palette? = palettes.firstOrNull { palette -> palette.tabs.any { it.id == tab } }
    fun tab(id: Int): PaletteTab? = palettes.firstNotNullOfOrNull { palette -> palette.tabs.firstOrNull { it.id == id } }
    fun home(id: String): Home? = homes.firstOrNull { it.id == id }

    /** Whether an open palette has it, in any tab. */
    fun holds(id: String): Boolean = open.any { palette -> palette.tabs.any { it.root.cell(id) != null } }
}
