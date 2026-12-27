package nz.adjmunro.toolbelt.modulemap

import com.intellij.ui.scale.JBUIScale
import com.intellij.util.ui.JBUI
import nz.adjmunro.toolbelt.canvas.Bounds
import nz.adjmunro.toolbelt.canvas.Drawing
import nz.adjmunro.toolbelt.canvas.LineStyle
import nz.adjmunro.toolbelt.canvas.MapColors
import nz.adjmunro.toolbelt.canvas.MapItem
import nz.adjmunro.toolbelt.canvas.MapLines
import nz.adjmunro.toolbelt.canvas.Route
import java.awt.Font
import java.awt.font.FontRenderContext
import kotlin.math.ceil

/** What decides how a map is drawn, apart from the map. */
internal data class MapOptions(
    val withTests: Boolean,
    /** The key of the module that has everything connected to it, if the rest is left out. */
    val around: String?,
    val font: Font,
)

internal class DrawnModule(val module: MapModule, override val box: Bounds, /** Of its group, or null if there are no more. */ val tint: Int?) : MapItem {
    override val key: String get() = module.key
    override val text: String get() = module.label
}

internal class DrawnArrow(val from: Int, val to: Int, val arrow: MapArrow, val route: Route)

internal fun linesOf(arrows: List<DrawnArrow>) = MapLines(arrows.map { styleOf(it.arrow) to it.route })

private fun styleOf(arrow: MapArrow) = if (arrow.isForTests) LineStyle.DOTTED else if (arrow.isDeclared) LineStyle.PLAIN else LineStyle.DASHED

/** A map with a place for everything, ready to paint. It never changes. */
internal class MapDrawing(
    val modules: List<DrawnModule>,
    /** By their place in [modules]. */
    val arrows: List<DrawnArrow>,
    val options: MapOptions,
    bounds: Bounds?,
) : Drawing<DrawnModule>(modules, bounds) {
    override val font: Font get() = options.font

    val arrowsOf: List<List<DrawnArrow>> = List(modules.size) { ArrayList<DrawnArrow>() }.also { lists ->
        for (arrow in arrows) {
            lists[arrow.from] += arrow
            lists[arrow.to] += arrow
        }
    }

    val lines = linesOf(arrows)

    companion object {
        val EMPTY = MapDrawing(emptyList(), emptyList(), MapOptions(false, null, Font(Font.DIALOG, Font.PLAIN, 12)), null)
    }
}

/** Slow for a big map, so not on the EDT. */
internal fun draw(map: ModuleMap, options: MapOptions, checkCanceled: () -> Unit = {}): MapDrawing {
    val around = options.around?.let { key -> map.modules.indexOfFirst { it.key == key } }?.takeIf { it >= 0 }
    val shown = map.shown(options.withTests, around)
    val context = FontRenderContext(null, true, true)
    val metrics = options.font.getLineMetrics("Ag", context)
    val height = ceil(metrics.ascent + metrics.descent).toInt() + JBUI.scale(2 * PADDING_Y)
    val sizes = shown.modules.map { number ->
        Size(ceil(options.font.getStringBounds(map.modules[number].label, context).width).toInt() + JBUI.scale(2 * PADDING_X), height)
    }
    val places = shown.modules.withIndex().associate { it.value to it.index }
    val deciding = shown.arrows.filterNot { it.isForTests }
    val links = deciding.map { Link(places.getValue(it.from), places.getValue(it.to), if (it.isDeclared) 0 else 1) }
    val layout = layOut(sizes, links, Spacing(JBUIScale.scale(1f).toDouble()), shown.onlyForTests, checkCanceled)

    val routes = deciding.zip(layout.routes).toMap()
    val arrows = shown.arrows.map { arrow ->
        val (from, to) = places.getValue(arrow.from) to places.getValue(arrow.to)
        DrawnArrow(from, to, arrow, routes[arrow] ?: directRoute(layout.boxes[from], layout.boxes[to]))
    }
    // From the whole map, so that a group keeps its colour whatever is shown.
    val tints = tints(map.modules)
    val modules = shown.modules.zip(layout.boxes) { number, box -> map.modules[number].let { DrawnModule(it, box, tints[it.group]) } }
    return MapDrawing(modules, arrows, if (around == null) options.copy(around = null) else options, layout.bounds)
}

internal const val PADDING_X = 10
internal const val PADDING_Y = 5

/**
 * A colour for each group, by its name, so that a new group rarely changes the colour of another. If there are too many
 * groups, those with a single module go without, and then those that come last.
 */
internal fun tints(modules: List<MapModule>, colours: Int = MapColors.TINTS): Map<String, Int> {
    val groups = modules.mapNotNull { it.group }.groupingBy { it }.eachCount()
    val taken = HashMap<Int, String>()
    val sorted = groups.keys.sortedWith(compareBy({ groups.getValue(it) == 1 }, { it }))
    return buildMap {
        for (group in sorted) {
            if (taken.size == colours) break
            val first = Math.floorMod(group.hashCode(), colours)
            val tint = generateSequence(first) { (it + 1) % colours }.first { it !in taken }
            taken[tint] = group
            put(group, tint)
        }
    }
}
