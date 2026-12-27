package nz.adjmunro.toolbelt.canvas

import com.intellij.ui.scale.JBUIScale
import com.intellij.util.ui.GraphicsUtil
import com.intellij.util.ui.JBUI
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Graphics2D
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.geom.Path2D
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Paints arrows, as far as they are in [clip], which is on screen, with [g]. A map adds its boxes. */
abstract class CanvasPainter(protected val g: Graphics2D, clip: Rectangle, protected val view: MapView) {
    protected val inSight = Bounds(view.toMapX(clip.x.toDouble()), view.toMapY(clip.y.toDouble()), clip.width / view.scale, clip.height / view.scale)

    /** Thin lines stay visible when everything is small. */
    protected val lineWidth: Float = JBUIScale.scale(1f) * max(1.0, 0.6 / view.scale).toFloat()

    init {
        GraphicsUtil.setupAntialiasing(g)
        GraphicsUtil.setupAAPainting(g)
        // From here on every place is one on the map.
        g.transform(view.transform)
    }

    /** Whether there were too many lines to paint them well. */
    var isRough = false
        private set

    /** If it has to be [isQuick], many lines get rough edges. */
    protected fun paintArrows(lines: MapLines, color: Color, width: Float, isQuick: Boolean = false) {
        g.color = color
        for ((style, curves) in lines.curves) {
            val shown = curves.filter { isInSight(it.bounds) }
            g.stroke = strokeOf(style, width * lineWidth)
            val hasTooMany = isQuick && shown.size > MANY
            if (hasTooMany) isRough = true
            if (hasTooMany) g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF)
            for (curve in shown) g.draw(pathOf(curve))
            if (hasTooMany) g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        }
        for (curve in lines.tips) if (isInSight(curve.bounds)) paintTip(curve)
    }

    protected fun isInSight(bounds: Bounds): Boolean {
        val spare = JBUI.scale(TIP)
        return bounds.right + spare >= inSight.x && bounds.x - spare <= inSight.right && bounds.bottom + spare >= inSight.y && bounds.y - spare <= inSight.bottom
    }

    /** Whether letters of this [size] are too small to read, and slow to paint. */
    protected fun isTooSmall(size: Float): Boolean = size * view.scale < SMALLEST_TEXT

    private fun pathOf(curve: Curve) = Path2D.Double().apply {
        moveTo(curve.x1, curve.y1)
        if (curve.y1 == curve.y2) lineTo(curve.x2, curve.y2) else curveTo(curve.cx1, curve.cy1, curve.cx2, curve.cy2, curve.x2, curve.y2)
    }

    private fun paintTip(curve: Curve) {
        val length = JBUI.scale(TIP) * min(lineWidth / JBUIScale.scale(1f), 2f).toDouble()
        // Back along the way the line comes in, and out to both sides of it.
        val (dx, dy) = curve.cx2 - curve.x2 to curve.cy2 - curve.y2
        val distance = hypot(dx, dy)
        val (backX, backY) = if (distance == 0.0) -length to 0.0 else dx / distance * length to dy / distance * length
        g.fill(Path2D.Double().apply {
            moveTo(curve.x2, curve.y2)
            lineTo(curve.x2 + backX - backY * SLIMNESS, curve.y2 + backY + backX * SLIMNESS)
            lineTo(curve.x2 + backX + backY * SLIMNESS, curve.y2 + backY - backX * SLIMNESS)
            closePath()
        })
    }

    private fun strokeOf(style: LineStyle, width: Float): BasicStroke {
        val dashes = when (style) {
            LineStyle.PLAIN -> null
            LineStyle.DASHED -> floatArrayOf(6 * width, 4 * width)
            LineStyle.DOTTED -> floatArrayOf(1.5f * width, 3 * width)
        }
        // Ends that stick out would close the gaps between the dots.
        return BasicStroke(width, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND, 10f, dashes, 0f)
    }

    private companion object {
        const val TIP = 7
        const val SLIMNESS = 0.45
        const val SMALLEST_TEXT = 4.5

        /** More smooth lines than there is time for between two frames. */
        const val MANY = 250
    }
}
