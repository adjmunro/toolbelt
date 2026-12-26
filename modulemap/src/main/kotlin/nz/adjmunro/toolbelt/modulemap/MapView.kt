package nz.adjmunro.toolbelt.modulemap

import java.awt.Point
import java.awt.geom.AffineTransform
import kotlin.math.max
import kotlin.math.min

/** Which part of the map is on screen: a point of the map is at `x + scale * its own x`. */
internal data class MapView(val scale: Double = 1.0, val x: Double = 0.0, val y: Double = 0.0) {
    fun toMapX(screenX: Double) = (screenX - x) / scale
    fun toMapY(screenY: Double) = (screenY - y) / scale

    fun toScreen(box: Bounds) = Bounds(x + box.x * scale, y + box.y * scale, box.width * scale, box.height * scale)

    fun movedBy(dx: Double, dy: Double) = copy(x = x + dx, y = y + dy)

    /** Whatever is at [at] stays there. */
    fun scaledTo(newScale: Double, at: Point): MapView =
        MapView(newScale, at.x - toMapX(at.x.toDouble()) * newScale, at.y - toMapY(at.y.toDouble()) * newScale)

    /** Never so far off that there is nothing left to see. */
    fun keptInSight(map: Bounds, width: Int, height: Int): MapView {
        val margin = min(SIGHT, min(width, height) / 2.0)
        val shown = toScreen(map)
        val dx = max(margin - shown.right, 0.0) + min(width - margin - shown.x, 0.0)
        val dy = max(margin - shown.bottom, 0.0) + min(height - margin - shown.y, 0.0)
        return if (dx == 0.0 && dy == 0.0) this else movedBy(dx, dy)
    }

    val transform: AffineTransform get() = AffineTransform(scale, 0.0, 0.0, scale, x, y)

    companion object {
        const val LARGEST = 3.0
        const val SMALLEST = 0.1
        private const val SIGHT = 80.0

        /** All of [map] in the middle, at its real size if there is room for that. */
        fun fitting(map: Bounds, width: Int, height: Int, margin: Int): MapView {
            val room = min((width - 2.0 * margin) / map.width, (height - 2.0 * margin) / map.height)
            val scale = min(1.0, max(room, 0.01))
            return MapView(scale, width / 2.0 - map.centerX * scale, height / 2.0 - map.centerY * scale)
        }
    }
}
