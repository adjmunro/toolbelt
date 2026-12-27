package nz.adjmunro.toolbelt.verticalmap.picture

import com.intellij.openapi.util.text.StringUtil
import com.intellij.util.ui.JBUI
import nz.adjmunro.toolbelt.canvas.Bounds
import nz.adjmunro.toolbelt.canvas.ItemCanvas
import nz.adjmunro.toolbelt.canvas.MapColors
import nz.adjmunro.toolbelt.canvas.MapView
import nz.adjmunro.toolbelt.canvas.Named
import nz.adjmunro.toolbelt.verticalmap.MapSpot
import java.awt.Color
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Point
import java.awt.Rectangle
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Paints a [MapPicture] and lets you move around in it, along the paths. */
internal class VerticalCanvas : ItemCanvas<PictureItem, MapPicture>("Vertical map", MapPicture.empty()) {
    /** What to do with an item at a click, or at Enter. The flag says whether to go to its editor. */
    var onOpen: (PictureItem, goThere: Boolean) -> Unit = { _, _ -> }

    /** What to do with a function or box that was typed and is behind a closed one. */
    var onReveal: (MapSpot) -> Unit = {}

    override fun open(item: PictureItem, goThere: Boolean) = onOpen(item, goThere)

    override fun toolTipFor(item: PictureItem): String? =
        item.tip.takeIf { it.isNotEmpty() }?.let { "<html>${StringUtil.escapeXmlEntities(it).replace("\n", "<br>")}</html>" }

    override fun describe(index: Int): String {
        val item = drawing.items[index]
        val box = drawing.boxes.getOrNull(item.owner) ?: return "data class"
        if (item.kind != ItemKind.BOX) return "in ${drawing.items[box.lines.first()].text}"
        val arrows = drawing.arrows.count { it.from == item.owner } to drawing.arrows.count { it.to == item.owner }
        return "${box.part.heading}, ${if (box.isStart) "the start, " else ""}uses ${arrows.first}, used by ${arrows.second}"
    }

    override fun actionFor(item: PictureItem): String? = if (item.aim is Aim.Nothing) null else if (item.aim is Aim.Open || item.aim is Aim.ListAll) "Show the rest" else if (item.aim is Aim.KeepLooking) "Keep looking" else "Open code"

    override fun fillOf(item: PictureItem): Color = drawing.boxes.getOrNull(item.owner)?.part?.tint?.fill ?: MapColors.tint(null).fill

    override fun paintAll(g: Graphics2D, clip: Rectangle, drawing: MapPicture, view: MapView, isFaded: Boolean, isQuick: Boolean): Boolean =
        PicturePainter(g, clip, drawing, view).run { paintAll(isFaded, isQuick); isRough }

    override fun paintFocus(g: Graphics2D, clip: Rectangle, focused: Int, selected: Int?) = PicturePainter(g, clip, drawing, view).paintFocus(focused, selected)

    override fun paintComponent(g: Graphics) {
        super.paintComponent(g)
        val own = g.create() as Graphics2D
        PicturePainter(own, g.clipBounds ?: Rectangle(size), drawing, view).paintHeadings(view.toMapY(0.0))
        own.dispose()
    }

    /** A heading that stays at the top hides what is under it. */
    override fun itemAt(point: Point): Int {
        val (x, y) = view.toMapX(point.x.toDouble()) to view.toMapY(point.y.toDouble())
        val top = view.toMapY(0.0)
        return if (y < top + drawing.headingHeight && drawing.lanesUnder(top).any { x >= it.bounds.x && x < it.bounds.right }) -1 else super.itemAt(point)
    }

    override val coveredAtTop: Double get() = drawing.headingHeight * view.scale

    /** The box that the map starts at. */
    override val home: Int?
        get() = drawing.map?.startsAt?.firstNotNullOfOrNull(drawing::itemOf)?.let { drawing.boxes[drawing.items[it].owner].lines.first() }

    /**
     * How a new map comes up: all of it, or if that would be too small to read, the start with whatever is around it. The button
     * still fits everything in.
     */
    fun showFirst() {
        fit()
        val map = drawing.bounds ?: return
        if (view.scale >= READABLE || width == 0) return
        val start = drawing.map?.startsAt?.firstNotNullOfOrNull(drawing::itemOf)?.let { drawing.items[it] } ?: return
        val box = drawing.boxes[start.owner].bounds
        val scale = COMFORTABLE
        val row = start.box.takeIf { start.kind != ItemKind.BOX } ?: Bounds(box.x, box.y, 0.0, 0.0)
        // The title and what comes after it, unless the start is further down than that.
        val middle = max(box.y + min(box.height / 2, height / scale * 0.3), row.y - height / scale * 0.4)
        // No further than to the edges, or there would be room left on one side that the other needs.
        fun place(size: Int, from: Double, length: Double, middle: Double): Double {
            val margin = JBUI.scale(FIRST_MARGIN)
            if (length * scale <= size - 2 * margin) return size / 2.0 - (from + length / 2) * scale
            return (size / 2.0 - middle * scale).coerceIn(size - margin - (from + length) * scale, margin - from * scale)
        }
        moveTo(MapView(scale, place(width, map.x, map.width, box.centerX), place(height, map.y, map.height, middle)))
    }

    /**
     * Shows [opened], which has more on it than before because of a click on [clicked], or less. What came stays where that was.
     * Anything else could leave it out of sight, as a map with thirty more boxes is a lot higher.
     */
    fun showOpened(opened: MapPicture, clicked: String) {
        val before = view
        val (from, wasFitted) = drawing.boxes.firstOrNull { it.name == clicked }?.bounds?.let(before::toScreen) to isFitted
        val known = drawing.boxes.mapTo(HashSet()) { it.name }
        show(opened)
        if (from == null || wasFitted && view.scale >= READABLE) return
        val new = opened.boxes.filter { it.name !in known }.sortedBy { it.bounds.y }
        // If it is no longer there, it was a folded part, and all of that is in one column. Or it is in one now.
        val to = (opened.numberOf(clicked)?.let(opened.boxes::get) ?: opened.boxes.firstOrNull { it.name == clicked } ?: new.getOrNull(new.size / 2) ?: return).bounds
        moveTo(MapView(before.scale, from.x - to.x * before.scale, from.y - to.y * before.scale))
    }

    /** Goes back to the zoom of [before] if a map that is fitted in has become too small to read. */
    fun keepReadable(before: MapView) {
        if (view.scale < READABLE && before.scale > view.scale) moveTo(before)
    }

    // Typing

    private class Hidden(override val key: String, override val text: String, val spot: MapSpot) : Named

    /** What is behind a closed box can be found too. The labels can't, as they say little about where one is. */
    override val searchable: List<Named>
        get() = drawing.items.filter { it.kind in FOUND } + hidden

    private var hiddenOf: MapPicture? = null
    private var hidden: List<Hidden> = emptyList()
        get() {
            if (hiddenOf !== drawing) {
                hiddenOf = drawing
                field = drawing.map?.boxes.orEmpty().flatMap { box ->
                    val spots = listOf(MapSpot(box.name, null)) + box.functions.map { MapSpot(box.name, it.name) }
                    val interfaces = listOfNotNull(box.interfaces.takeIf { it.isNotEmpty() }?.let { names -> Hidden(keyOfInterface(box.name), names.joinToString { shortName(it) }, spots.first()) })
                    interfaces + spots.map { Hidden(it.function?.let { name -> keyOf(box.name, name) } ?: keyOf(box.name), it.function ?: shortName(box.name), it) }
                }.filter { drawing.indexOf(it.key) == null }
            }
            return field
        }

    override fun jumpTo(found: Named) {
        if (found is Hidden) onReveal(found.spot) else super.jumpTo(found)
    }

    // The arrow keys

    /** Where the last step along a path came from, so that the opposite key leads back. */
    private var cameFrom: Pair<String, String>? = null

    /** Left and right follow the path, up and down go from line to line and from box to box. */
    override fun selectNext(direction: Direction) {
        val current = drawing.indexOf(selected)
        if (current == null) {
            drawing.map?.startsAt?.firstNotNullOfOrNull(drawing::itemOf)?.let { select(it, isScrolling = true) } ?: super.selectNext(direction)
            return
        }
        val item = drawing.items[current]
        val next = if (item.kind == ItemKind.DATA) nextToData(current, direction) else if (direction.x != 0) alongPath(item, direction) else nextInColumn(current, direction)
        if (next == null) return
        val before = item.key
        select(next, isScrolling = true)
        cameFrom = if (direction.x != 0) drawing.items[next].key to before else null
    }

    private fun alongPath(item: PictureItem, direction: Direction): Int? {
        cameFrom?.takeIf { it.first == item.key }?.second?.let { drawing.indexOf(it) }?.let { back ->
            if ((drawing.items[back].box.centerX - item.box.centerX) * direction.x > 0) return back
        }
        val found = drawing.paths?.next(item.spots, isDown = direction == Direction.RIGHT).orEmpty().mapNotNull(drawing::itemOf).distinct()
        return found.minByOrNull { abs(drawing.items[it].box.centerY - item.box.centerY) }
    }

    private fun nextInColumn(current: Int, direction: Direction): Int? {
        val item = drawing.items[current]
        val box = drawing.boxes[item.owner]
        val place = box.lines.indexOf(current) + direction.y
        box.lines.getOrNull(place)?.let { return it }
        val others = drawing.boxes.filter { it !== box && it.bounds.x == box.bounds.x && (it.bounds.y - box.bounds.y) * direction.y > 0 }
        if (direction.y < 0) return others.maxByOrNull { it.bounds.y }?.lines?.last()
        return others.minByOrNull { it.bounds.y }?.lines?.first() ?: nearest(drawing.items.indices.filter { drawing.items[it].kind == ItemKind.DATA }, item.box)
    }

    private fun nextToData(current: Int, direction: Direction): Int? {
        val box = drawing.items[current].box
        val data = drawing.items.indices.filter { drawing.items[it].kind == ItemKind.DATA }
        if (direction.x != 0) return (current + direction.x).takeIf { it in data }
        val rows = data.filter { (drawing.items[it].box.y - box.y) * direction.y > 0 }
        val nextRow = if (direction.y > 0) rows.minOfOrNull { drawing.items[it].box.y } else rows.maxOfOrNull { drawing.items[it].box.y }
        if (nextRow != null) return nearest(rows.filter { drawing.items[it].box.y == nextRow }, box)
        if (direction.y > 0) return null
        // Back up to the lowest box of the nearest column.
        val lowest = drawing.boxes.groupBy { it.bounds.x }.values.map { column -> column.maxBy { it.bounds.y } }
        return lowest.minByOrNull { aside(it.bounds, box) }?.lines?.last()
    }

    private fun nearest(items: List<Int>, to: Bounds): Int? = items.minByOrNull { aside(drawing.items[it].box, to) + abs(drawing.items[it].box.y - to.y) }

    private fun aside(a: Bounds, b: Bounds) = max(0.0, max(a.x - b.right, b.x - a.right))

    private companion object {
        /** Below this, nobody can read a map. */
        const val READABLE = 0.55
        const val COMFORTABLE = 0.8
        const val FIRST_MARGIN = 16

        val FOUND = setOf(ItemKind.BOX, ItemKind.INTERFACE, ItemKind.FUNCTION, ItemKind.DATA)
    }
}
