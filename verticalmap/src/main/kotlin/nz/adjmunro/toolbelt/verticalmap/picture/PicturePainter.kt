package nz.adjmunro.toolbelt.verticalmap.picture

import com.intellij.ui.ColorUtil
import com.intellij.ui.scale.JBUIScale
import com.intellij.util.ui.JBUI
import nz.adjmunro.toolbelt.canvas.Bounds
import nz.adjmunro.toolbelt.canvas.CanvasPainter
import nz.adjmunro.toolbelt.canvas.MapColors
import nz.adjmunro.toolbelt.canvas.MapLines
import nz.adjmunro.toolbelt.canvas.MapView
import nz.adjmunro.toolbelt.verticalmap.MapSpot
import nz.adjmunro.toolbelt.verticalmap.Part
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Graphics2D
import java.awt.Rectangle
import java.awt.geom.Ellipse2D
import java.awt.geom.Line2D
import java.awt.geom.Path2D
import java.awt.geom.Rectangle2D
import java.awt.geom.RoundRectangle2D
import kotlin.math.max

internal val Part.tint: MapColors.Tint
    get() = MapColors.tint(
        when (this) {
            Part.UI -> 0
            Part.VIEW_MODEL -> 3
            Part.MIDDLE -> 1
            Part.END -> 2
        },
    )

/** Paints what is in [clip], which is on screen, with [g]. */
internal class PicturePainter(g: Graphics2D, clip: Rectangle, private val picture: MapPicture, view: MapView) : CanvasPainter(g, clip, view) {
    private val scale = JBUIScale.scale(1f).toDouble()

    /** For whatever isn't a name in the code. The theme's own grey is hard to read on a tint. */
    private val secondary: Color get() = ColorUtil.mix(MapColors.background, MapColors.text, 0.62)
    private val link: Color get() = JBUI.CurrentTheme.Link.Foreground.ENABLED

    /** Everything, all of it [isFaded] if something is to stand out from it. If it has to be [isQuick], many lines get rough edges. */
    fun paintAll(isFaded: Boolean, isQuick: Boolean) {
        for (lane in picture.lanes) paintLane(lane)
        paintArrows(picture.lines, shade(MapColors.arrow, isFaded), 1f, isQuick)
        for (box in picture.boxes) paintBox(box, isFaded)
        paintStrip(isFaded)
        for (item in picture.items) if (item.kind == ItemKind.DATA) paintData(item, isFaded)
    }

    /** What stands out: the [focused] item with its path, and the border of the one at [selected]. */
    fun paintFocus(focused: Int, selected: Int?) {
        val item = picture.items[focused]
        val path = picture.pathOf(item) ?: return
        val arrows = path.calls.mapNotNullTo(LinkedHashSet(), picture::arrowOf)
        paintArrows(MapLines(arrows.map { it.style to it.route }), MapColors.accent, 1.6f)
        val boxes = (path.spots.mapNotNull { picture.numberOf(it.box) } + item.owner).filter { it >= 0 }.toSortedSet()
        for (number in boxes) paintBox(picture.boxes[number], isFaded = false, path.spots, focused)
        for (data in picture.items) if (data.kind == ItemKind.DATA && (data === item || item.kind != ItemKind.DATA && data.spots.any { it in path.spots })) paintData(data, isFaded = false)
        if (selected != null) paintSelection(picture.items[selected], isFaded = selected != focused)
        // The pointer is on it. What is selected says so by itself.
        if (selected != focused) paintUnderline(item)
    }

    private fun shade(color: Color, isFaded: Boolean) = if (isFaded) MapColors.faded(color) else color

    private fun paintLane(lane: PictureLane) {
        if (!isInSight(lane.bounds)) return
        val arc = 12 * scale
        g.color = laneColor(lane)
        g.fill(lane.bounds.let { RoundRectangle2D.Double(it.x, it.y, it.width, it.height, arc, arc) })
        paintHeading(lane, lane.bounds.y)
    }

    private fun paintHeading(lane: PictureLane, top: Double) {
        val font = picture.fonts.heading
        if (isTooSmall(font.size2D)) return
        g.font = font
        g.color = secondary
        // Still in sight if only the left of a wide part isn't.
        val width = g.getFontMetrics(font).stringWidth(lane.part.heading) + 2 * LANE_INSET * scale
        val x = view.toMapX(0.0).coerceIn(lane.bounds.x, max(lane.bounds.x, lane.bounds.right - width))
        g.drawString(lane.part.heading, (x + LANE_INSET * scale).toFloat(), (top + 21 * scale).toFloat())
    }

    /** Where the top of a part is out of sight, its heading moves down to where the sight begins. Last of all, as it is above the boxes. */
    fun paintHeadings(top: Double) {
        for (lane in picture.lanes) {
            val height = 30 * scale
            if (lane.bounds.y >= top || lane.bounds.bottom < top + height || !isInSight(lane.bounds)) continue
            g.color = laneColor(lane)
            g.fill(Rectangle2D.Double(lane.bounds.x, top, lane.bounds.width, height))
            paintHeading(lane, top)
        }
    }

    private fun laneColor(lane: PictureLane) = ColorUtil.mix(MapColors.background, lane.part.tint.fill, 0.3)

    /** If there is a [path], only the lines on it stand out. */
    private fun paintBox(box: PictureBox, isFaded: Boolean, path: Set<MapSpot>? = null, focused: Int = -1) {
        if (!isInSight(box.bounds)) return
        val tint = box.part.tint
        val shape = rounded(box.bounds)
        if (box.boxes.size > 1) {
            // A stack of them.
            val behind = Bounds(box.bounds.x + 4 * scale, box.bounds.y + 4 * scale, box.bounds.width, box.bounds.height)
            g.color = shade(ColorUtil.mix(MapColors.background, tint.fill, 0.7), isFaded)
            g.fill(rounded(behind))
            g.color = shade(tint.border, isFaded)
            g.stroke = BasicStroke(lineWidth)
            g.draw(rounded(behind))
        }
        g.color = shade(tint.fill, isFaded)
        g.fill(shape)
        g.color = shade(tint.border, isFaded)
        g.stroke = BasicStroke(lineWidth)
        g.draw(shape)
        if (box.isStart) paintStart(box, isFaded)
        if (box.ruleY != null) {
            g.color = shade(ColorUtil.mix(tint.fill, tint.border, 0.5), isFaded)
            g.draw(Line2D.Double(box.bounds.x + 1, box.ruleY, box.bounds.right - 1, box.ruleY))
        }
        for (number in box.lines) {
            val item = picture.items[number]
            val isOff = path != null && (item.kind == ItemKind.FUNCTION || item.aim is Aim.ListAll) && item.spots.none { it in path }
            paintLine(item, isFaded || isOff)
        }
    }

    private fun paintStart(box: PictureBox, isFaded: Boolean) {
        g.color = shade(MapColors.text, isFaded)
        g.stroke = BasicStroke(1.6f * lineWidth)
        val around = 3 * scale
        g.draw(rounded(Bounds(box.bounds.x - around, box.bounds.y - around, box.bounds.width + 2 * around, box.bounds.height + 2 * around), 10 * scale))
    }

    private fun paintLine(item: PictureItem, isFaded: Boolean) {
        val font = picture.fonts.of(item.kind)
        if (isTooSmall(font.size2D)) return
        g.font = font
        g.color = shade(
            when (item.kind) {
                ItemKind.BOX, ItemKind.FUNCTION, ItemKind.DATA -> MapColors.text
                ItemKind.MORE -> link
                ItemKind.NOTE -> if (item.aim is Aim.KeepLooking) link else secondary
                else -> secondary
            },
            isFaded,
        )
        g.drawString(item.label, textX(item), textY(item))
        if (item.isStart) {
            // The outline shows the box, and this the line.
            g.color = shade(MapColors.text, isFaded)
            g.fill(Ellipse2D.Double(item.box.x + 3.5 * scale, item.box.centerY - 1.5 * scale, 3.5 * scale, 3.5 * scale))
        }
    }

    private fun textX(item: PictureItem) = (item.box.x + PADDING_X * scale).toFloat()

    private fun textY(item: PictureItem): Float {
        val metrics = g.getFontMetrics(picture.fonts.of(item.kind))
        // The title is the first line of its box, and its area is all of that.
        val middle = if (item.kind == ItemKind.BOX) item.box.y + 6 * scale + (metrics.ascent + metrics.descent + 4 * scale) / 2 else item.box.centerY
        return (middle + (metrics.ascent - metrics.descent) / 2.0).toFloat()
    }

    private fun paintUnderline(item: PictureItem) {
        if (item.aim is Aim.Nothing) return
        val metrics = g.getFontMetrics(picture.fonts.of(item.kind))
        if (isTooSmall(picture.fonts.of(item.kind).size2D)) return
        g.color = MapColors.text
        g.stroke = BasicStroke(max(1f, lineWidth) * 0.8f)
        val (x, y) = textX(item).toDouble() to textY(item) + 2 * scale
        g.draw(Line2D.Double(x, y, x + metrics.stringWidth(item.label), y))
    }

    private fun paintSelection(item: PictureItem, isFaded: Boolean) {
        val inset = if (item.kind == ItemKind.BOX || item.kind == ItemKind.DATA) 0.0 else 2 * scale
        val bounds = item.box.let { Bounds(it.x + inset, it.y, it.width - 2 * inset, it.height) }
        val accent = MapColors.accent
        if (inset > 0) {
            g.color = Color(accent.red, accent.green, accent.blue, if (isFaded) 15 else 60)
            g.fill(rounded(bounds, 4 * scale))
        }
        g.color = if (isFaded) MapColors.faded(accent) else accent
        g.stroke = BasicStroke((if (inset > 0) 1.2f else 2f) * lineWidth)
        g.draw(rounded(bounds, (if (inset > 0) 4 else 8) * scale))
    }

    private fun paintStrip(isFaded: Boolean) {
        val font = picture.fonts.heading
        if (isTooSmall(font.size2D)) return
        g.font = font
        g.color = secondary
        val metrics = g.getFontMetrics(font)
        picture.dataHeading?.let { (x, y) -> g.drawString(DATA_HEADING, (x + LANE_INSET * scale).toFloat(), (y + (metrics.ascent - metrics.descent) / 2.0).toFloat()) }
        g.color = shade(MapColors.arrow, isFaded)
        g.stroke = BasicStroke(1.4f * lineWidth, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        for ((x, y) in picture.dataMarks) g.draw(Path2D.Double().apply {
            moveTo(x - 2 * scale, y - 4 * scale)
            lineTo(x + 2 * scale, y)
            lineTo(x - 2 * scale, y + 4 * scale)
        })
    }

    private fun paintData(item: PictureItem, isFaded: Boolean) {
        if (!isInSight(item.box)) return
        val tint = MapColors.tint(null)
        val shape = rounded(item.box, item.box.height)
        g.color = shade(tint.fill, isFaded)
        g.fill(shape)
        g.color = shade(tint.border, isFaded)
        g.stroke = BasicStroke(lineWidth)
        g.draw(shape)
        paintLine(item, isFaded)
    }

    private fun rounded(bounds: Bounds, arc: Double = 8 * scale) = RoundRectangle2D.Double(bounds.x, bounds.y, bounds.width, bounds.height, arc, arc)

    private companion object {
        const val PADDING_X = 10
    }
}
