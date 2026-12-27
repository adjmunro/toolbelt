package nz.adjmunro.toolbelt.canvas

import java.awt.Font

/** Something with a name that can be typed. */
interface Named {
    /** Stays the same when the map is drawn again. */
    val key: String
    val text: String
}

/** Something on a map that can be pointed at and selected. */
interface MapItem : Named {
    val box: Bounds
}

/** A map with a place for everything, ready to paint. It never changes. */
abstract class Drawing<out I : MapItem>(
    /** If one is inside another, it comes later. */
    val items: List<I>,
    val bounds: Bounds?,
) {
    private val numbers = items.withIndex().associate { it.value.key to it.index }

    abstract val font: Font

    fun indexOf(key: String?): Int? = numbers[key]
}

enum class LineStyle { PLAIN, DASHED, DOTTED }

/** Many arrows share the last part of the way. Painted once for each arrow, it would be bolder, and slow. */
class MapLines(routes: List<Pair<LineStyle, Route>>) {
    val curves: Map<LineStyle, Collection<Curve>> = routes.groupBy({ it.first }, { it.second }).mapValues { (_, same) -> same.flatMapTo(LinkedHashSet()) { it } }

    /** Those that end in an arrow head. */
    val tips: Collection<Curve> = routes.mapNotNullTo(LinkedHashSet()) { it.second.lastOrNull() }
}
