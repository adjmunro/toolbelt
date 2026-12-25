package nz.adjmunro.toolbelt.palette

import java.awt.Point
import java.awt.Rectangle
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

// Works out from the pointer where something would land. Everything is in screen coordinates.

/** A window that something can be dropped on. */
internal class Site(
    val window: Window,
    val bounds: Rectangle,
    /** Null for a window without tabs. */
    val strip: Rectangle? = null,
    val tabs: List<Rectangle> = emptyList(),
    val content: Rectangle = bounds,
    /** The tool windows on show. */
    val cells: Map<String, Rectangle> = emptyMap(),
    /** For the main window: what the tool window would take up on that side, or in its old place. */
    val dockArea: (Side?, Boolean) -> Rectangle = { _, _ -> content },
) {
    sealed interface Window {
        data class OfPalette(val id: Int) : Window

        /** One that the IDE itself floats. */
        data class OfToolWindow(val id: String) : Window
        data object Main : Window
    }
}

internal sealed interface Spot {
    data class Beside(val side: Side, val toolWindow: String?, val share: Float = 0.5f) : Spot
    data class InStrip(val index: Int) : Spot
    data class Dock(val side: Side?, val split: Boolean) : Spot
}

/** [area] is what the preview fills. [joined] is the new size of a window that another one was put up against. */
internal data class Landing(val window: Site.Window, val spot: Spot, val area: Rectangle, val joined: Rectangle? = null)

internal sealed interface Outcome {
    data class Lands(val landing: Landing) : Outcome

    /** Over nothing. */
    data object Free : Outcome

    /** Back where it came from. */
    data object Stays : Outcome
}

private const val EDGE = 0.25
private const val REACH = 12
private const val MARK = 80

/**
 * [sites] has the topmost window first, and not the one that is being dragged. [moving] is that window's own rectangle,
 * if a whole window is dragged. [source] is the tool window or front tab that is dragged out of a palette. With [several]
 * tool windows, the main window can only send each back to its old place.
 */
internal fun land(pointer: Point, sites: List<Site>, moving: Rectangle? = null, source: Source? = null, several: Boolean = false): Outcome {
    for (site in sites) {
        if (!site.bounds.contains(pointer)) continue
        if (site.window is Site.Window.Main) {
            // A window can just as well be meant to lie on top of the main one. And the toolbar and the status bar take nothing.
            if (moving != null || !site.content.contains(pointer)) break
            return Outcome.Lands(dock(pointer, site, several))
        }
        return inside(pointer, site, source?.takeIf { it.window == site.window })
    }
    return moving?.let { against(it, sites) }?.let(Outcome::Lands) ?: Outcome.Free
}

/** Something that is part of a palette: one tool window, or the whole front tab if [toolWindow] is null. */
internal class Source(val window: Site.Window, val toolWindow: String?)

private fun inside(pointer: Point, site: Site, source: Source?): Outcome {
    fun lands(spot: Spot, area: Rectangle) = Outcome.Lands(Landing(site.window, spot, area))
    val strip = site.strip
    if (strip != null && strip.contains(pointer)) {
        val index = site.tabs.indexOfFirst { pointer.x < it.centerX }.let { if (it < 0) site.tabs.size else it }
        val x = site.tabs.getOrNull(index)?.x ?: site.tabs.lastOrNull()?.let { it.x + it.width } ?: strip.x
        return lands(Spot.InStrip(index), Rectangle(x, strip.y, MARK, strip.height).intersection(strip))
    }
    // The front tab can't land in itself.
    if (source != null && source.toolWindow == null) return Outcome.Stays
    val (id, cell) = site.cells.entries.firstOrNull { it.value.contains(pointer) } ?: return lands(Spot.InStrip(site.tabs.size), site.content)
    if (id == source?.toolWindow) return Outcome.Stays
    val x = (pointer.x - cell.x).toDouble() / cell.width
    val y = (pointer.y - cell.y).toDouble() / cell.height
    val (side, distance) = listOf(Side.LEFT to x, Side.RIGHT to 1 - x, Side.TOP to y, Side.BOTTOM to 1 - y).minBy { it.second }
    return if (distance < EDGE) lands(Spot.Beside(side, id), cell.part(side, 0.5f)) else lands(Spot.InStrip(site.tabs.size), site.content)
}

/** The main window has the places that the IDE offers there. In the middle, a tool window goes to its old one. */
private fun dock(pointer: Point, site: Site, several: Boolean): Landing {
    fun at(side: Side?, split: Boolean) = Landing(site.window, Spot.Dock(side, split), if (several) site.content else site.dockArea(side, split))
    val x = (pointer.x - site.content.x).toDouble() / site.content.width
    val y = (pointer.y - site.content.y).toDouble() / site.content.height
    val (side, distance) = listOf(Side.LEFT to x, Side.RIGHT to 1 - x, Side.BOTTOM to 1 - y).minBy { it.second }
    return if (several || distance >= EDGE) at(null, false) else at(side, split = if (side == Side.BOTTOM) x > 0.5 else y > 0.5)
}

/** Edge against edge. They have to be close, and next to each other for at least half of the shorter one. */
private fun against(moving: Rectangle, sites: List<Site>): Landing? = sites.withIndex().firstNotNullOfOrNull { (index, site) ->
    if (site.window is Site.Window.Main) return@firstNotNullOfOrNull null
    val at = site.bounds
    val tall = min(at.y + at.height, moving.y + moving.height) - max(at.y, moving.y)
    val wide = min(at.x + at.width, moving.x + moving.width) - max(at.x, moving.x)
    val besides = tall * 2 >= min(at.height, moving.height)
    val stacked = wide * 2 >= min(at.width, moving.width)
    val gaps = listOfNotNull(
        (Side.RIGHT to abs(moving.x - at.x - at.width)).takeIf { besides },
        (Side.LEFT to abs(moving.x + moving.width - at.x)).takeIf { besides },
        (Side.BOTTOM to abs(moving.y - at.y - at.height)).takeIf { stacked },
        (Side.TOP to abs(moving.y + moving.height - at.y)).takeIf { stacked },
    )
    val (side, gap) = gaps.minByOrNull { it.second } ?: return@firstNotNullOfOrNull null
    if (gap > REACH) return@firstNotNullOfOrNull null
    // Behind another window, the user can't see that there is an edge.
    val edge = at.edgeNextTo(side, moving)
    if (sites.take(index).any { it.bounds.contains(edge) }) return@firstNotNullOfOrNull null
    // The two become one window as large as both.
    val joined = Rectangle(at)
    if (side.isVertical) joined.height += moving.height else joined.width += moving.width
    if (side == Side.LEFT) joined.x -= moving.width
    if (side == Side.TOP) joined.y -= moving.height
    val share = if (side.isVertical) moving.height.toFloat() / joined.height else moving.width.toFloat() / joined.width
    Landing(site.window, Spot.Beside(side, null, share), at.part(side, EDGE.toFloat()), joined)
}

/** The middle of the stretch where [other] lies along [side], just inside. */
private fun Rectangle.edgeNextTo(side: Side, other: Rectangle): Point {
    val x = (max(x, other.x) + min(x + width, other.x + other.width)) / 2
    val y = (max(y, other.y) + min(y + height, other.y + other.height)) / 2
    return when (side) {
        Side.LEFT -> Point(this.x, y)
        Side.RIGHT -> Point(this.x + width - 1, y)
        Side.TOP -> Point(x, this.y)
        Side.BOTTOM -> Point(x, this.y + height - 1)
    }
}

internal fun Rectangle.part(side: Side, share: Float): Rectangle {
    val w = (width * share).toInt()
    val h = (height * share).toInt()
    return when (side) {
        Side.LEFT -> Rectangle(x, y, w, height)
        Side.RIGHT -> Rectangle(x + width - w, y, w, height)
        Side.TOP -> Rectangle(x, y, width, h)
        Side.BOTTOM -> Rectangle(x, y + height - h, width, h)
    }
}
