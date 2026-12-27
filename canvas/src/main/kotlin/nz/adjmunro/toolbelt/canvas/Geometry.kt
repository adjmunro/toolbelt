package nz.adjmunro.toolbelt.canvas

import kotlin.math.max
import kotlin.math.min

data class Bounds(val x: Double, val y: Double, val width: Double, val height: Double) {
    val right: Double get() = x + width
    val bottom: Double get() = y + height
    val centerX: Double get() = x + width / 2
    val centerY: Double get() = y + height / 2

    fun contains(px: Double, py: Double): Boolean = px >= x && px < right && py >= y && py < bottom

    fun union(other: Bounds): Bounds {
        val (left, top) = min(x, other.x) to min(y, other.y)
        return Bounds(left, top, max(right, other.right) - left, max(bottom, other.bottom) - top)
    }
}

/** A cubic curve, or a straight line if it stays at one height. */
data class Curve(
    val x1: Double, val y1: Double, val cx1: Double, val cy1: Double, val cx2: Double, val cy2: Double, val x2: Double, val y2: Double,
) {
    val bounds: Bounds
        get() {
            val (left, top) = minOf(minOf(x1, cx1), minOf(cx2, x2)) to minOf(minOf(y1, cy1), minOf(cy2, y2))
            return Bounds(left, top, maxOf(maxOf(x1, cx1), maxOf(cx2, x2)) - left, maxOf(maxOf(y1, cy1), maxOf(cy2, y2)) - top)
        }

    fun reversed() = Curve(x2, y2, cx2, cy2, cx1, cy1, x1, y1)

    fun movedBy(x: Double, y: Double) = Curve(x1 + x, y1 + y, cx1 + x, cy1 + y, cx2 + x, cy2 + y, x2 + x, y2 + y)

    companion object {
        /** From one side to the other, level at both ends. */
        fun across(x1: Double, y1: Double, x2: Double, y2: Double): Curve {
            val middle = (x1 + x2) / 2
            return Curve(x1, y1, middle, y1, middle, y2, x2, y2)
        }
    }
}

/** The way an arrow takes, from its start to its tip. */
typealias Route = List<Curve>
