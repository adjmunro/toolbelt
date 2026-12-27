package nz.adjmunro.toolbelt.verticalmap.picture

import com.intellij.ui.scale.JBUIScale
import com.intellij.util.ui.JBUI
import nz.adjmunro.toolbelt.canvas.Bounds
import nz.adjmunro.toolbelt.canvas.Drawing
import nz.adjmunro.toolbelt.canvas.LineStyle
import nz.adjmunro.toolbelt.canvas.MapItem
import nz.adjmunro.toolbelt.canvas.MapLines
import nz.adjmunro.toolbelt.canvas.Route
import nz.adjmunro.toolbelt.verticalmap.CodeLink
import nz.adjmunro.toolbelt.verticalmap.CodePointer
import nz.adjmunro.toolbelt.verticalmap.MapBox
import nz.adjmunro.toolbelt.verticalmap.MapCall
import nz.adjmunro.toolbelt.verticalmap.Conversion
import nz.adjmunro.toolbelt.verticalmap.MapData
import nz.adjmunro.toolbelt.verticalmap.MapNote
import nz.adjmunro.toolbelt.verticalmap.MapSpot
import nz.adjmunro.toolbelt.verticalmap.Part
import nz.adjmunro.toolbelt.verticalmap.VerticalMap
import java.awt.Font
import java.awt.font.FontRenderContext
import java.awt.font.TextAttribute
import kotlin.math.ceil
import kotlin.math.max

/** What a click on an item does. */
internal sealed interface Aim {
    /** Opens the first of these, or asks which if there are more. */
    class Code(val places: List<CodeLink>) : Aim

    /** Shows what is behind the closed [box]. */
    class Open(val box: String) : Aim

    /** Lists every function of [box]. */
    class ListAll(val box: String) : Aim

    /** Searches again, for as long as it takes. */
    data object KeepLooking : Aim

    data object Nothing : Aim
}

/** How far the text of a heading is from the edge of its part. */
internal const val LANE_INSET = 16

internal enum class ItemKind { BOX, INTERFACE, FUNCTION, OPENED_BY, LABEL, NOTE, MORE, DATA }

/** Something on the map that can be pointed at: a box, a line in one, or a data class. */
internal class PictureItem(
    override val key: String,
    override val text: String,
    override val box: Bounds,
    val kind: ItemKind,
    /** As it is painted, which is shorter if [text] is too long. */
    val label: String,
    /** The qualified name, and what else there is to say. */
    val tip: String,
    val aim: Aim,
    /** The number of its box, or -1 for a data class. */
    val owner: Int,
    /** The functions that it is about. Their path stands out with it. */
    val spots: Set<MapSpot>,
    /** A function that the map was drawn for. */
    val isStart: Boolean = false,
) : MapItem

/** A box, or several that are folded into one. */
internal class PictureBox(
    val name: String,
    val part: Part,
    val bounds: Bounds,
    val isStart: Boolean,
    /** Those in it. More than one if it is folded. */
    val boxes: List<MapBox>,
    /** The numbers of its lines. */
    val lines: List<Int>,
    /** Where to paint a thin line between the title and the rest. Null if there is nothing below. */
    val ruleY: Double?,
)

internal class PictureArrow(val from: Int, val to: Int, val style: LineStyle, val route: Route)

internal class PictureLane(val part: Part, val bounds: Bounds)

/** The fonts of a map, from the one that the IDE uses for labels. */
internal class Fonts(val plain: Font) {
    val title: Font = plain.deriveFont(Font.BOLD)
    val small: Font = plain.deriveFont(plain.size2D * 0.86f)
    val heading: Font = small.deriveFont(mapOf(TextAttribute.WEIGHT to TextAttribute.WEIGHT_SEMIBOLD))

    fun of(kind: ItemKind): Font = when (kind) {
        ItemKind.BOX -> title
        ItemKind.FUNCTION, ItemKind.DATA -> plain
        else -> small
    }
}

/** A map with a place for everything, ready to paint. It never changes. */
internal class MapPicture(
    val map: VerticalMap?,
    val folds: Folds?,
    val boxes: List<PictureBox>,
    val arrows: List<PictureArrow>,
    val lanes: List<PictureLane>,
    items: List<PictureItem>,
    /** Between two groups of data classes, the second of which is made from the first. */
    val dataMarks: List<Pair<Double, Double>>,
    val dataHeading: Pair<Double, Double>?,
    val fonts: Fonts,
    bounds: Bounds?,
) : Drawing<PictureItem>(items, bounds) {
    override val font: Font get() = fonts.plain
    val lines = MapLines(arrows.map { it.style to it.route })
    val paths: Paths? = map?.let(::Paths)
    private val numbers = boxes.withIndex().associate { it.value.name to it.index }

    /** The number of the box that stands for [name]. Null if it is behind a closed one. */
    fun numberOf(name: String): Int? = folds?.placeOf(name)?.let(numbers::get)

    private val arrowsByEnds = arrows.withIndex().associate { (it.value.from to it.value.to) to it.index }

    fun arrowOf(call: MapCall): PictureArrow? {
        val ends = (numberOf(call.from.box) ?: return null) to (numberOf(call.to.box) ?: return null)
        return arrowsByEnds[ends]?.let(arrows::get)
    }

    /** How high the strip is that a heading takes up. */
    val headingHeight: Double = 30 * JBUIScale.scale(1f).toDouble()

    /** The parts whose heading has to move down to [top], where the sight begins, as their own top is above that. */
    fun lanesUnder(top: Double): List<PictureLane> = lanes.filter { it.bounds.y < top && it.bounds.bottom >= top + headingHeight }

    /** What stands out with [item]. */
    fun pathOf(item: PictureItem): Path? = if (item.kind == ItemKind.DATA) paths?.between(item.spots) else paths?.through(item.spots)

    /** The item for a function or a whole box, if it is in sight. */
    fun itemOf(spot: MapSpot): Int? {
        val box = numberOf(spot.box) ?: return null
        val line = spot.function?.let { indexOf(keyOf(spot.box, it)) ?: indexOf(keyOfRest(spot.box)) }
        return line ?: indexOf(keyOf(boxes[box].name))
    }

    companion object {
        fun empty(font: Font = Font(Font.DIALOG, Font.PLAIN, 12)) = MapPicture(null, null, emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), null, Fonts(font), null)
    }
}

internal fun keyOf(box: String) = "box $box"
internal fun keyOf(box: String, function: String) = "function $box.$function"
internal fun keyOfInterface(box: String) = "interface $box"
internal fun keyOfRest(box: String) = "rest $box"
internal fun keyOf(data: MapData) = "data ${data.name}"

internal val Part.heading: String
    get() = when (this) {
        Part.UI -> "UI"
        Part.VIEW_MODEL -> "ViewModel"
        Part.MIDDLE -> "Domain and data"
        Part.END -> "Network and storage"
    }

internal fun shortName(name: String) = name.substringAfterLast('.')

/** Where a definition is, as that says more than what it is called: `DataModule` for `app.di.DataModule.bindsBooks`. */
private fun labelName(name: String): String = classIn(name) ?: name.substringAfterLast('.')

/** `MainActivity` for `app.MainActivity.onCreate`. Null for a function outside a class. */
private fun classIn(name: String): String? = name.split('.').filter { it != "Companion" }.let { parts -> parts.getOrNull(parts.size - 2)?.takeIf { it.first().isUpperCase() } }

internal fun countOf(part: Part, count: Int) = "$count ${if (part == Part.UI) "screens" else "ViewModels"}"

/** What the picture of a map shows of the code beyond what the search says. */
internal class AboutCode(
    /** The spots that are functions and not properties. They have brackets after their name. */
    val functions: Set<MapSpot> = emptySet(),
    val conversions: Set<Conversion> = emptySet(),
)

/** Finds a place for everything on [map]. Slow for a big one, so not on the EDT. */
internal fun picture(map: VerticalMap, folds: Folds, about: AboutCode, font: Font, checkCanceled: () -> Unit = {}): MapPicture =
    PictureMaker(map, folds, about, Fonts(font), checkCanceled).make()

private class PictureMaker(
    private val map: VerticalMap,
    private val folds: Folds,
    private val about: AboutCode,
    private val fonts: Fonts,
    private val checkCanceled: () -> Unit,
) {
    private val context = FontRenderContext(null, true, true)
    private val scale = JBUIScale.scale(1f).toDouble()
    private val heights = ItemKind.entries.associateWith { kind -> fonts.of(kind).getLineMetrics("Ag", context).let { ceil((it.ascent + it.descent).toDouble()) + lineGap(kind) * scale } }

    private fun lineGap(kind: ItemKind) = if (kind == ItemKind.FUNCTION) 3 else if (kind == ItemKind.BOX) 4 else 2

    private fun widthOf(text: String, kind: ItemKind) = fonts.of(kind).getStringBounds(text, context).width

    /**
     * Keeps the start and the last words, as `CompositeUserNewsResourceRepository` is a repository above all. That makes it
     * `CompositeUserNews…Repository`.
     */
    private fun shorten(text: String, kind: ItemKind, room: Double): String {
        if (widthOf(text, kind) <= room) return text
        val end = text.indices.filter { it > 0 && text[it].isUpperCase() && !text[it - 1].isUpperCase() }.firstOrNull { widthOf(text.substring(it), kind) <= room * 0.5 }
            ?.let(text::substring) ?: text.takeLast(MOST_OF_END)
        fun cut(start: Int) = text.take(start) + "…" + end
        return cut((text.length - end.length downTo 1).firstOrNull { widthOf(cut(it), kind) <= room } ?: 1)
    }

    /** One line of a box, before it has a place. */
    private inner class Line(val key: String, val text: String, val kind: ItemKind, val tip: String, val aim: Aim, val spots: Set<MapSpot>, val isFirstOfGroup: Boolean = false) {
        // An interface is written as Kotlin does it.
        val label = (if (kind == ItemKind.INTERFACE) ": " else "") + shorten(text, kind, WIDEST * scale)
        val width = widthOf(label, kind)
        val height = heights.getValue(kind)
    }

    private inner class Draft(val name: String, val part: Part, val boxes: List<MapBox>, val lines: List<Line>) {
        /** The name, and the interfaces it goes by. */
        val titles = if (lines.getOrNull(1)?.kind == ItemKind.INTERFACE) 2 else 1
        val gapAfterTitle = if (lines.size > titles) 4 * scale else 0.0
        val gaps = lines.count { it.isFirstOfGroup } * 3 * scale
        val width = max(NARROWEST * scale, lines.maxOf { it.width } + 2 * PADDING_X * scale)
        val height = lines.sumOf { it.height } + 2 * PADDING_Y * scale + gapAfterTitle + gaps
        val port = PADDING_Y * scale + lines.first().height / 2
    }

    private fun display(box: String, function: String?): String {
        val name = function ?: shortName(box)
        return if (MapSpot(box, function) in about.functions) "$name()" else name
    }

    fun make(): MapPicture {
        val shown = LinkedHashMap<String, MutableList<MapBox>>()
        for (box in map.boxes.sortedWith(compareBy({ it.part }, { it.name }))) folds.placeOf(box.name)?.let { shown.getOrPut(it, ::ArrayList) += box }
        val drafts = shown.map { (name, boxes) -> if (name == boxes.first().name) boxDraft(boxes.single()) else foldedDraft(name, boxes) }
        val numbers = drafts.withIndex().associate { it.value.name to it.index }

        val ends = map.arrows.mapNotNull { arrow ->
            val from = folds.placeOf(arrow.from) ?: return@mapNotNull null
            val to = folds.placeOf(arrow.to) ?: return@mapNotNull null
            if (from == to) null else (numbers.getValue(from) to numbers.getValue(to)) to arrow.isDashed
        }.groupBy({ it.first }, { it.second }).toSortedMap(compareBy({ it.first }, { it.second }))
        val links = ends.map { (pair, dashed) -> LayoutLink(pair.first, pair.second, if (dashed.all { it }) 1 else 0) }
        val layout = layOutColumns(drafts.map { LayoutBox(it.part, it.width, it.height, it.port) }, links, Gaps(scale), checkCanceled)
        val arrows = links.zip(layout.routes) { link, route -> PictureArrow(link.from, link.to, if (link.style == 1) LineStyle.DASHED else LineStyle.PLAIN, route) }

        val items = ArrayList<PictureItem>()
        val starts = map.startsAt.mapTo(HashSet()) { it.box }
        val boxes = drafts.zip(layout.boxes).mapIndexed { number, (draft, bounds) -> placeLines(draft, bounds, number, draft.boxes.any { it.name in starts }, items) }
        val lanes = layout.lanes.map { PictureLane(it.part, it.bounds) }
        val area = lanes.map { it.bounds }.reduce(Bounds::union)
        val strip = placeData(area, items)
        return MapPicture(map, folds, boxes, arrows, lanes, items, strip.marks, strip.heading, fonts, strip.bounds?.let(area::union) ?: area)
    }

    private fun placeLines(draft: Draft, bounds: Bounds, number: Int, isStart: Boolean, items: MutableList<PictureItem>): PictureBox {
        val own = ArrayList<Int>()
        var y = bounds.y + PADDING_Y * scale
        var ruleY: Double? = null
        for ((index, line) in draft.lines.withIndex()) {
            if (index == draft.titles) {
                ruleY = y + draft.gapAfterTitle / 2
                y += draft.gapAfterTitle
            }
            if (line.isFirstOfGroup) y += 3 * scale
            own += items.size
            // The title stands for the whole box, so that there is no gap to miss it by.
            val area = if (index == 0) bounds else Bounds(bounds.x, y, bounds.width, line.height)
            items += PictureItem(line.key, line.text, area, line.kind, line.label, line.tip, line.aim, number, line.spots, isStart = line.kind == ItemKind.FUNCTION && line.spots.any(map.startsAt::contains))
            y += line.height
        }
        return PictureBox(draft.name, draft.part, bounds, isStart, draft.boxes, own, ruleY)
    }

    private fun boxDraft(box: MapBox): Draft {
        val spots = box.functions.mapTo(LinkedHashSet()) { MapSpot(box.name, it.name) }.apply { add(MapSpot(box.name, null)) }
        val behind = folds.behind[box.name]
        val lines = ArrayList<Line>()
        lines += Line(keyOf(box.name), display(box.name, null), ItemKind.BOX, box.name, Aim.Code(links(box.name, box.code)), spots)
        if (box.interfaces.isNotEmpty()) {
            val names = box.interfaces.joinToString { shortName(it) }
            lines += Line(keyOfInterface(box.name), names, ItemKind.INTERFACE, box.interfaces.joinToString("\n"), lines.first().aim, spots)
        }
        val listed = folds.listed(box)
        for (function in listed) {
            val spot = MapSpot(box.name, function.name)
            lines += Line(keyOf(box.name, function.name), display(box.name, function.name), ItemKind.FUNCTION, "${box.name}.${function.name}", Aim.Code(links("${box.name}.${function.name}", function.code)), setOf(spot))
        }
        if (listed.size < box.functions.size) {
            val left = box.functions.filter { it !in listed }
            lines += Line(keyOfRest(box.name), "${left.size} more functions", ItemKind.MORE, left.joinToString("\n") { it.name }, Aim.ListAll(box.name), left.mapTo(LinkedHashSet()) { MapSpot(box.name, it.name) })
        }
        val details = ArrayList<Line>()
        if (box.openedBy.size > MOST_OPENERS) {
            details += Line("opened by ${box.name}", "opened from ${box.openedBy.size} places", ItemKind.OPENED_BY, box.openedBy.joinToString("\n") { it.name }, Aim.Code(box.openedBy), spots)
        } else for (opener in box.openedBy) {
            details += Line("opened by ${box.name} ${opener.name}", "opened by ${listOfNotNull(classIn(opener.name), shortName(opener.name)).distinct().joinToString(".")}", ItemKind.OPENED_BY, opener.name, Aim.Code(listOf(opener)), spots)
        }
        for (label in box.labels) details += Line("label ${box.name} ${label.name}", "[${labelName(label.name)}]", ItemKind.LABEL, "Provided by ${label.name}", Aim.Code(listOf(label)), spots)
        for (note in box.notes) details += when (note) {
            MapNote.MoreUses -> Line("note ${box.name}", "More uses. Keep looking?", ItemKind.NOTE, "The search from here ran out of time. There may be more that uses it, or that it uses", Aim.KeepLooking, spots)
            is MapNote.UsedThrough -> Line("note ${box.name} ${note.type}", "Used through ${shortName(note.type)}", ItemKind.NOTE, "${note.type} has too many implementations to follow all of them", Aim.Nothing, spots)
        }
        if (behind != null) details += Line("more ${box.name}", if (behind == 1) "+1 box" else "+$behind boxes", ItemKind.MORE, "Show what else it is joined to, near or far", Aim.Open(box.name), spots)
        // A little apart from the functions.
        details.firstOrNull()?.let { first -> details[0] = Line(first.key, first.text, first.kind, first.tip, first.aim, first.spots, isFirstOfGroup = box.functions.isNotEmpty()) }
        return Draft(box.name, box.part, listOf(box), lines + details)
    }

    private fun foldedDraft(name: String, boxes: List<MapBox>): Draft {
        val part = boxes.first().part
        val text = countOf(part, boxes.size)
        val spots = boxes.flatMapTo(LinkedHashSet()) { box -> box.functions.map { MapSpot(box.name, it.name) } + MapSpot(box.name, null) }
        val names = boxes.map { shortName(it.name) }
        val tip = (names.take(LISTED) + if (names.size > LISTED) listOf("and ${names.size - LISTED} more") else emptyList()).joinToString("\n")
        return Draft(name, part, boxes, listOf(Line(keyOf(name), text, ItemKind.BOX, tip, Aim.Open(name), spots)))
    }

    private fun links(name: String, code: List<CodePointer>) = code.map { CodeLink(name, it) }

    private class Strip(val marks: List<Pair<Double, Double>>, val heading: Pair<Double, Double>?, val bounds: Bounds?)

    /** In rows below the map, from what comes off the network to what the UI shows. */
    private fun placeData(area: Bounds, items: MutableList<PictureItem>): Strip {
        if (map.data.isEmpty()) return Strip(emptyList(), null, null)
        val height = heights.getValue(ItemKind.DATA) + 6 * scale
        val top = area.bottom + STRIP_GAP * scale
        val left = area.x + 2 * LANE_INSET * scale + widthOf(DATA_HEADING, ItemKind.LABEL)
        val right = max(area.right, left + 3 * NARROWEST * scale)
        val marks = ArrayList<Pair<Double, Double>>()
        var x = left
        var y = top
        for (group in stripOf(map, about.conversions)) for ((index, entry) in group.withIndex()) {
            val text = shortName(entry.data.name)
            val label = shorten(text, ItemKind.DATA, WIDEST * scale)
            val width = widthOf(label, ItemKind.DATA) + 2 * PADDING_X * scale
            val gap = if (x == left) 0.0 else scale * if (index == 0) GROUP_GAP else if (entry.isMadeFromLast) MARK_GAP else CHIP_GAP
            if (x > left && x + gap + width > right) {
                x = left
                y += height + CHIP_GAP * scale
            } else x += gap
            // At the start of a row as well, or it would look like a new group.
            if (entry.isMadeFromLast) marks += (x - MARK_GAP * scale / 2) to (y + height / 2)
            items += PictureItem(keyOf(entry.data), text, Bounds(x, y, width, height), ItemKind.DATA, label, entry.data.name, Aim.Code(listOf(CodeLink(entry.data.name, entry.data.code))), -1, entry.data.usedBy.toSet())
            x += width
        }
        val end = items.filter { it.kind == ItemKind.DATA }.map { it.box }.reduce(Bounds::union)
        return Strip(marks, area.x to top + height / 2, Bounds(area.x, top, end.right - area.x, end.bottom - top))
    }

    private companion object {
        const val WIDEST = 210
        const val NARROWEST = 96
        const val PADDING_X = 10
        const val PADDING_Y = 6
        const val STRIP_GAP = 14
        const val CHIP_GAP = 8
        const val MARK_GAP = 22
        const val GROUP_GAP = 34
        const val MOST_OPENERS = 2
        const val LISTED = 12
        const val MOST_OF_END = 8
    }
}

internal const val DATA_HEADING = "Data"
