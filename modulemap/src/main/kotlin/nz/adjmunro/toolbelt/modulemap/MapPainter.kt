package nz.adjmunro.toolbelt.modulemap

import com.intellij.ui.scale.JBUIScale
import com.intellij.util.ui.GraphicsUtil
import com.intellij.util.ui.JBUI
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Graphics2D
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.geom.Path2D
import java.awt.geom.RoundRectangle2D
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Paints what is in [clip], which is on screen, with [g]. */
internal class MapPainter(
    private val g: Graphics2D,
    clip: Rectangle,
    private val drawing: MapDrawing,
    private val view: MapView,
) {
    private val inSight = Bounds(view.toMapX(clip.x.toDouble()), view.toMapY(clip.y.toDouble()), clip.width / view.scale, clip.height / view.scale)

    /** Thin lines stay visible when everything is small. */
    private val lineWidth = JBUIScale.scale(1f) * max(1.0, 0.6 / view.scale).toFloat()

    init {
        GraphicsUtil.setupAntialiasing(g)
        GraphicsUtil.setupAAPainting(g)
        // From here on every place is one on the map.
        g.transform(view.transform)
    }

    /** Whether there were too many lines to paint them well. */
    var isRough = false
        private set

    /** Everything, all of it [isFaded] if something is to stand out from it. If it has to be [isQuick], many lines get rough edges. */
    fun paintAll(isFaded: Boolean, isQuick: Boolean) {
        paintArrows(drawing.lines, if (isFaded) MapColors.faded(MapColors.arrow) else MapColors.arrow, 1f, isQuick)
        for (module in drawing.modules) paintModule(module, isFaded)
    }

    /** What stands out: the module at [focused] with its arrows and those at the other ends, and the border of the one at [selected]. */
    fun paintFocus(focused: Int?, selected: Int?) {
        if (selected != null && selected != focused) paintModule(drawing.modules[selected], isFaded = true, isSelected = true)
        if (focused == null) return
        val arrows = drawing.arrowsOf[focused]
        paintArrows(MapLines(arrows), MapColors.accent, 1.6f)
        for (index in arrows.flatMapTo(sortedSetOf(focused)) { listOf(it.from, it.to) }) paintModule(drawing.modules[index], isFaded = false, isSelected = index == selected)
    }

    private fun paintArrows(lines: MapLines, color: Color, width: Float, isQuick: Boolean = false) {
        g.color = color
        for ((kind, curves) in lines.curves) {
            val shown = curves.filter { isInSight(it.bounds) }
            g.stroke = strokeOf(kind, width * lineWidth)
            val hasTooMany = isQuick && shown.size > MANY
            if (hasTooMany) isRough = true
            if (hasTooMany) g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF)
            for (curve in shown) g.draw(pathOf(curve))
            if (hasTooMany) g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        }
        for (curve in lines.tips) if (isInSight(curve.bounds)) paintTip(curve)
    }

    private fun isInSight(bounds: Bounds): Boolean {
        val spare = JBUI.scale(TIP)
        return bounds.right + spare >= inSight.x && bounds.x - spare <= inSight.right && bounds.bottom + spare >= inSight.y && bounds.y - spare <= inSight.bottom
    }

    private fun pathOf(curve: Curve) = Path2D.Double().apply {
        moveTo(curve.x1, curve.y1)
        if (curve.y1 == curve.y2) lineTo(curve.x2, curve.y2) else curveTo(curve.cx1, curve.cy1, curve.cx2, curve.cy2, curve.x2, curve.y2)
    }

    private fun paintTip(curve: Curve) {
        val length = JBUI.scale(TIP) * min(lineWidth / JBUIScale.scale(1f), 2f).toDouble()
        val back = if (curve.cx2 > curve.x2) length else -length
        g.fill(Path2D.Double().apply {
            moveTo(curve.x2, curve.y2)
            lineTo(curve.x2 + back, curve.y2 - length * 0.45)
            lineTo(curve.x2 + back, curve.y2 + length * 0.45)
            closePath()
        })
    }

    private fun paintModule(module: DrawnModule, isFaded: Boolean, isSelected: Boolean = false) {
        if (!isInSight(module.box)) return
        fun shade(color: Color) = if (isFaded) MapColors.faded(color) else color
        val box = module.box
        val tint = MapColors.tint(module.tint)
        val arc = JBUI.scale(8).toDouble()
        val shape = RoundRectangle2D.Double(box.x, box.y, box.width, box.height, arc, arc)
        g.color = shade(tint.fill)
        g.fill(shape)
        g.color = if (isSelected) MapColors.accent else shade(tint.border)
        g.stroke = BasicStroke((if (isSelected) 2f else 1f) * lineWidth)
        g.draw(shape)

        val font = drawing.options.font
        // Too small to read, and slow to paint.
        if (font.size2D * view.scale < SMALLEST_TEXT) return
        g.font = font
        g.color = shade(MapColors.text)
        val metrics = g.getFontMetrics(font)
        g.drawString(module.module.label, (box.x + JBUI.scale(PADDING_X)).toFloat(), (box.centerY + (metrics.ascent - metrics.descent) / 2.0).toFloat())
    }

    private fun strokeOf(kind: LineKind, width: Float): BasicStroke {
        val dashes = when (kind) {
            LineKind.DECLARED -> null
            LineKind.ONLY_SYNCED -> floatArrayOf(6 * width, 4 * width)
            LineKind.FOR_TESTS -> floatArrayOf(1.5f * width, 3 * width)
        }
        // Ends that stick out would close the gaps between the dots.
        return BasicStroke(width, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND, 10f, dashes, 0f)
    }

    private companion object {
        const val TIP = 7
        const val SMALLEST_TEXT = 4.5

        /** More smooth lines than there is time for between two frames. */
        const val MANY = 250
    }
}
