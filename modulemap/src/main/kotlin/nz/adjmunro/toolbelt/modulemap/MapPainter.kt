package nz.adjmunro.toolbelt.modulemap

import com.intellij.util.ui.JBUI
import nz.adjmunro.toolbelt.canvas.CanvasPainter
import nz.adjmunro.toolbelt.canvas.MapColors
import nz.adjmunro.toolbelt.canvas.MapView
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Graphics2D
import java.awt.Rectangle
import java.awt.geom.RoundRectangle2D

/** Paints what is in [clip], which is on screen, with [g]. */
internal class MapPainter(g: Graphics2D, clip: Rectangle, private val drawing: MapDrawing, view: MapView) : CanvasPainter(g, clip, view) {
    /** Everything, all of it [isFaded] if something is to stand out from it. If it has to be [isQuick], many lines get rough edges. */
    fun paintAll(isFaded: Boolean, isQuick: Boolean) {
        paintArrows(drawing.lines, if (isFaded) MapColors.faded(MapColors.arrow) else MapColors.arrow, 1f, isQuick)
        for (module in drawing.modules) paintModule(module, isFaded)
    }

    /** What stands out: the module at [focused] with its arrows and those at the other ends, and the border of the one at [selected]. */
    fun paintFocus(focused: Int, selected: Int?) {
        if (selected != null && selected != focused) paintModule(drawing.modules[selected], isFaded = true, isSelected = true)
        val arrows = drawing.arrowsOf[focused]
        paintArrows(linesOf(arrows), MapColors.accent, 1.6f)
        for (index in arrows.flatMapTo(sortedSetOf(focused)) { listOf(it.from, it.to) }) paintModule(drawing.modules[index], isFaded = false, isSelected = index == selected)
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
        if (isTooSmall(font.size2D)) return
        g.font = font
        g.color = shade(MapColors.text)
        val metrics = g.getFontMetrics(font)
        g.drawString(module.module.label, (box.x + JBUI.scale(PADDING_X)).toFloat(), (box.centerY + (metrics.ascent - metrics.descent) / 2.0).toFloat())
    }
}
