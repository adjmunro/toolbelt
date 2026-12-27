package nz.adjmunro.toolbelt.modulemap

import com.intellij.openapi.util.text.StringUtil
import nz.adjmunro.toolbelt.canvas.ItemCanvas
import nz.adjmunro.toolbelt.canvas.MapColors
import nz.adjmunro.toolbelt.canvas.MapView
import java.awt.Color
import java.awt.Graphics2D
import java.awt.Rectangle

/** Paints a [MapDrawing] and lets you move around in it. */
internal class MapCanvas : ItemCanvas<DrawnModule, MapDrawing>("Module map", MapDrawing.EMPTY) {
    /** What to do with the module at a click, or at Enter. The flag says whether to go to its editor. */
    var onOpen: (MapModule, goThere: Boolean) -> Unit = { _, _ -> }

    override fun open(item: DrawnModule, goThere: Boolean) = onOpen(item.module, goThere)

    fun selectedModule(): MapModule? = selectedItem()?.module

    override fun toolTipFor(item: DrawnModule): String {
        val module = item.module
        val place = if (module.script == null) "${module.place}, no build file" else module.place
        return "<html>${StringUtil.escapeXmlEntities(module.label)}<br>${StringUtil.escapeXmlEntities(place)}</html>"
    }

    override fun describe(index: Int): String {
        val arrows = drawing.arrowsOf[index]
        val needs = arrows.count { it.from == index }
        return "depends on $needs, used by ${arrows.size - needs}"
    }

    override fun actionFor(item: DrawnModule): String = "Open build file"

    override fun fillOf(item: DrawnModule): Color = MapColors.tint(item.tint).fill

    override fun paintAll(g: Graphics2D, clip: Rectangle, drawing: MapDrawing, view: MapView, isFaded: Boolean, isQuick: Boolean): Boolean =
        MapPainter(g, clip, drawing, view).run { paintAll(isFaded, isQuick); isRough }

    override fun paintFocus(g: Graphics2D, clip: Rectangle, focused: Int, selected: Int?) = MapPainter(g, clip, drawing, view).paintFocus(focused, selected)
}
