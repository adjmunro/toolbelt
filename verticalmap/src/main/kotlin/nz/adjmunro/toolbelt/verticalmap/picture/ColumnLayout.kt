package nz.adjmunro.toolbelt.verticalmap.picture

import nz.adjmunro.toolbelt.canvas.Bounds
import nz.adjmunro.toolbelt.canvas.Curve
import nz.adjmunro.toolbelt.canvas.Curve.Companion.across
import nz.adjmunro.toolbelt.canvas.Route
import nz.adjmunro.toolbelt.canvas.crossings
import nz.adjmunro.toolbelt.canvas.settle
import nz.adjmunro.toolbelt.verticalmap.Part
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** A box as the layout sees it. */
internal class LayoutBox(
    val part: Part,
    val width: Double,
    val height: Double,
    /** Where arrows meet it, from its top. That is at the height of its title. */
    val port: Double,
)

/** From one box to another, by their place in the list. Lines of the same [style] to the same box share the last part of the way. */
internal data class LayoutLink(val from: Int, val to: Int, val style: Int = 0)

/** The columns of one part, with room around them. */
internal class Lane(val part: Part, val bounds: Bounds)

internal class ColumnLayout(val boxes: List<Bounds>, val routes: List<Route>, val lanes: List<Lane>)

/** Room around things, for a [scale] of 1. */
internal class Gaps(private val scale: Double = 1.0) {
    val betweenBoxes get() = 14 * scale

    /** With an arrow from one down to the other in between. */
    val betweenJoined get() = 26 * scale
    val besideLine get() = 10 * scale
    val betweenColumns get() = 64 * scale
    val widestBetweenColumns get() = 200 * scale
    val aroundLane get() = 16 * scale
    val aboveLane get() = 34 * scale
    
    /** How far an arrow around a box goes out, and each further one more. */
    val bulge get() = 12 * scale
    val moreBulge get() = 3 * scale
    val inset get() = 22 * scale
    val nearlyLevel get() = 8 * scale

    /** How far below the title an arrow meets a box if it leads back. All others begin or end at the title there. */
    val belowTitle get() = 10 * scale
    val aboveEdge get() = 5 * scale
}

/**
 * Puts the boxes into the columns of their parts, from the UI on the left to network and storage on the right. "Domain and
 * data" has as many columns as the path through it is long. The order in each column keeps crossings low, and an arrow
 * inside one leads down to the next box if it can. The same input always gives the same map.
 */
internal fun layOutColumns(boxes: List<LayoutBox>, links: List<LayoutLink>, gaps: Gaps = Gaps(), checkCanceled: () -> Unit = {}): ColumnLayout =
    if (boxes.isEmpty()) ColumnLayout(emptyList(), links.map { emptyList() }, emptyList()) else Columns(boxes, links.filter { it.from != it.to }.distinct(), gaps, checkCanceled).place(links)

/** The column of each box, from 0. Parts that have no box take no room. */
internal fun columnsOf(parts: List<Part>, links: List<LayoutLink>): List<Int> {
    val inside = middleColumns(parts, links)
    val widths = Part.entries.associateWith { part -> if (part !in parts) 0 else if (part == Part.MIDDLE) inside.values.max() + 1 else 1 }
    val first = Part.entries.associateWith { part -> Part.entries.takeWhile { it != part }.sumOf(widths::getValue) }
    return parts.mapIndexed { index, part -> first.getValue(part) + (inside[index] ?: 0) }
}

/** The columns inside "Domain and data": one more than the last of those that call it. */
private fun middleColumns(parts: List<Part>, links: List<LayoutLink>): Map<Int, Int> {
    val members = parts.indices.filter { parts[it] == Part.MIDDLE }
    if (members.isEmpty()) return emptyMap()
    val next = links.filter { parts[it.from] == Part.MIDDLE && parts[it.to] == Part.MIDDLE && it.from != it.to }.groupBy({ it.from }, { it.to }).mapValues { it.value.distinct().sorted() }
    // Without the links that lead back into a circle, in an order where everything comes before what it calls.
    val called = next.values.flatten().toSet()
    val open = HashSet<Int>()
    val done = LinkedHashSet<Int>()
    val forward = HashMap<Int, MutableList<Int>>()
    fun visit(node: Int) {
        open += node
        for (target in next[node].orEmpty()) {
            if (target in open) continue
            forward.getOrPut(node, ::ArrayList) += target
            if (target !in done) visit(target)
        }
        open -= node
        done += node
    }
    for (node in members.sortedBy { it in called }) if (node !in done) visit(node)
    val order = done.reversed()

    val column = members.associateWithTo(HashMap()) { 0 }
    for (node in order) for (target in forward[node].orEmpty()) column[target] = max(column.getValue(target), column.getValue(node) + 1)
    // Where there is a choice, next to what it calls. A repository then sits with the others, near the data.
    val last = column.values.max()
    for (node in done) {
        val furthest = forward[node]?.minOf { column.getValue(it) - 1 } ?: last
        val into = links.count { it.to == node && parts[it.from] <= Part.MIDDLE }
        val outOf = links.count { it.from == node && parts[it.to] >= Part.MIDDLE }
        if (furthest > column.getValue(node) && outOf >= into) column[node] = furthest
    }
    return column
}

private class Columns(private val boxes: List<LayoutBox>, private val links: List<LayoutLink>, private val gaps: Gaps, private val checkCanceled: () -> Unit) {
    /** A box, or the place where a line crosses a column. Its height is that of the arrows that meet it. */
    private class Spot(val box: Int?, val column: Int, val above: Double, val below: Double) {
        val before = ArrayList<Spot>()
        val after = ArrayList<Spot>()

        /** Those in the same column that it leads to. */
        val inside = ArrayList<Spot>()
        val insideFrom = ArrayList<Spot>()
        var position = 0
        var y = 0.0
        var wanted = 0.0
        var weight = 0.0
    }

    /** Lines that share their last part. */
    private data class Bundle(val end: Int, val style: Int, val isBack: Boolean)

    private val columnOf = columnsOf(boxes.map { it.part }, links)
    private val boxSpots = boxes.mapIndexed { index, box -> Spot(index, columnOf[index], box.port, box.height - box.port) }
    private val columns = List(columnOf.max() + 1) { ArrayList<Spot>() }

    /** The spots that each link goes through, from left to right. */
    private val ways = LinkedHashMap<LayoutLink, List<Spot>>()

    init {
        for (spot in boxSpots) columns[spot.column] += spot
        val crossingSpots = HashMap<Pair<Bundle, Int>, Spot>()
        val joined = HashSet<Pair<Spot, Spot>>()
        for (link in links.sortedWith(compareBy({ it.from }, { it.to }, { it.style }))) {
            val (from, to) = boxSpots[link.from] to boxSpots[link.to]
            if (from.column == to.column) {
                from.inside += to
                to.insideFrom += from
                continue
            }
            val isBack = from.column > to.column
            val (start, end) = if (isBack) to to from else from to to
            // A line back is shared up to where it comes from, as that is its right end.
            val bundle = Bundle(end.box!!, link.style, isBack)
            val way = arrayListOf(start)
            for (column in start.column + 1 until end.column) way += crossingSpots.getOrPut(bundle to column) { Spot(null, column, 0.0, 0.0).also { columns[column] += it } }
            way += end
            for ((first, second) in way.zipWithNext()) if (joined.add(first to second)) {
                first.after += second
                second.before += first
            }
            ways[link] = way
        }
    }

    fun place(all: List<LayoutLink>): ColumnLayout {
        order()
        align()
        repeat(4) { round ->
            straighten()
            level(isForward = round % 2 == 0)
        }
        val widths = columns.map { column -> column.maxOf { spot -> spot.box?.let { boxes[it].width } ?: 0.0 } }
        val left = DoubleArray(columns.size)
        var x = gaps.aroundLane
        for ((index, column) in columns.withIndex()) {
            left[index] = x
            // Where the lines go far up or down they need more room, or they would be next to upright.
            val steepness = column.flatMap { spot -> spot.after.map { abs(it.y - spot.y) } }.let { if (it.isEmpty()) 0.0 else it.average() }
            x += widths[index] + min(gaps.widestBetweenColumns, gaps.betweenColumns + steepness * 0.3)
        }
        val top = columns.minOf { column -> column.minOf { it.y - it.above } } - gaps.aboveLane
        val bottom = columns.maxOf { column -> column.maxOf { it.y + it.below } } + gaps.aroundLane - top
        fun rightOf(column: Int) = left[column] + widths[column]

        // Every box is as wide as its column, so that arrows end on one line.
        val placed = boxSpots.map { spot -> Bounds(left[spot.column], spot.y - spot.above - top, widths[spot.column], spot.above + spot.below) }
        val brackets = columns.indices.associateWith { 0 }.toMutableMap()
        val routes = HashMap<LayoutLink, Route>()
        for (link in links) {
            val way = ways[link]
            if (way == null) {
                routes[link] = insideRoute(link, placed) { column -> brackets.merge(column, 1, Int::plus)!! - 1 }
                continue
            }
            val isBack = boxSpots[link.from].column > boxSpots[link.to].column
            val route = way.zipWithNext().flatMap { (from, to) ->
                fun place(spot: Spot) = spot.y - top + if (isBack && spot.box != null) belowTitle(spot.box) else 0.0
                val (fromY, toY) = place(from) to place(to)
                listOfNotNull(
                    // Along the column first. Everything in it is above or below.
                    if (from.box == null) across(left[from.column], fromY, rightOf(from.column), fromY) else null,
                    across(rightOf(from.column), fromY, left[to.column], toY),
                )
            }
            routes[link] = if (isBack) route.asReversed().map { it.reversed() } else route
        }
        val lanes = Part.entries.mapNotNull { part ->
            val own = boxSpots.filter { boxes[it.box!!].part == part }.map { it.column }
            if (own.isEmpty()) return@mapNotNull null
            val start = left[own.min()] - gaps.aroundLane
            Lane(part, Bounds(start, 0.0, rightOf(own.max()) + gaps.aroundLane - start, bottom))
        }
        return ColumnLayout(placed, all.map { routes[it].orEmpty() }, lanes)
    }

    /** Straight down to the next box, or around those in between. In the first column on its free side. */
    private fun insideRoute(link: LayoutLink, placed: List<Bounds>, number: (Int) -> Int): Route {
        val (from, to) = placed[link.from] to placed[link.to]
        val column = columnOf[link.from]
        val isNext = columns[column].filter { it.box != null }.let { order -> abs(order.indexOf(boxSpots[link.from]) - order.indexOf(boxSpots[link.to])) == 1 }
        if (isNext) {
            val x = from.x + gaps.inset
            val (start, end) = if (from.y < to.y) from.bottom to to.y else from.y to to.bottom
            return listOf(Curve(x, start, x, start + (end - start) / 3, x, end - (end - start) / 3, x, end))
        }
        val (start, end) = from.y + boxes[link.from].port to to.y + boxes[link.to].port
        val out = gaps.bulge + min(number(column), 2) * gaps.moreBulge
        return if (column == 0) listOf(Curve(from.x, start, from.x - out, start, to.x - out, end, to.x, end))
        else (end + belowTitle(link.to)).let { below -> listOf(Curve(from.right, start, from.right + out, start, to.right + out, below, to.right, below)) }
    }

    private fun belowTitle(box: Int): Double = min(gaps.belowTitle, boxes[box].height - boxes[box].port - gaps.aboveEdge)

    // The order

    private fun number(column: List<Spot>) = column.forEachIndexed { index, spot -> spot.position = index }

    /**
     * Sorts each column by where the neighbours are, back and forth, then moves single boxes for as long as that helps. It
     * starts from two orders and takes the better result.
     */
    private fun order() {
        var best: List<List<Spot>>? = null
        var least = Long.MAX_VALUE
        for (first in listOf(columns.map { it.toList() }, columns.map { it.reversed() })) {
            take(first)
            var here = columns.map { it.toList() }
            var cost = cost()
            for (round in 0 until SWEEPS) {
                checkCanceled()
                sweep(isForward = round % 2 == 0)
                val now = cost()
                if (now < cost) {
                    cost = now
                    here = columns.map { it.toList() }
                }
            }
            take(here)
            moveSingles()
            cost = cost()
            if (cost < least) {
                least = cost
                best = columns.map { it.toList() }
            }
            if (least == 0L) break
        }
        take(best!!)
    }

    private fun take(order: List<List<Spot>>) = columns.zip(order) { column, spots ->
        column.clear()
        column += spots
        number(column)
    }

    private fun sweep(isForward: Boolean) {
        for (column in if (isForward) columns.drop(1) else columns.asReversed().drop(1)) {
            for (spot in column) {
                val neighbours = if (isForward) spot.before else spot.after
                spot.wanted = if (neighbours.isEmpty()) spot.position.toDouble() else neighbours.sumOf { it.position }.toDouble() / neighbours.size
            }
            column.sortBy { it.wanted }
            number(column)
        }
    }

    private fun moveSingles() {
        for (round in 0 until MOST_MOVES) {
            var isBetter = false
            for ((index, column) in columns.withIndex()) {
                if (column.size < 2) continue
                for (spot in column.toList()) {
                    checkCanceled()
                    val home = spot.position
                    val before = costAround(index)
                    if (before == 0L) break
                    // All the way in a small column. In a big one, that would take too long for what it brings.
                    val reach = if (column.size <= SMALL) column.size else 2
                    var least = before
                    var target = home
                    for (place in max(0, home - reach)..min(column.lastIndex, home + reach)) {
                        if (place == home) continue
                        move(column, spot, place)
                        val cost = costAround(index)
                        if (cost < least) {
                            least = cost
                            target = place
                        }
                    }
                    move(column, spot, target)
                    isBetter = isBetter || target != home
                }
            }
            if (!isBetter) break
        }
    }

    private fun move(column: MutableList<Spot>, spot: Spot, place: Int) {
        column.remove(spot)
        column.add(place, spot)
        number(column)
    }

    private fun cost(): Long = columns.indices.sumOf { crossingsAfter(it) + costInside(columns[it]) }

    private fun costAround(index: Int): Long = (if (index > 0) crossingsAfter(index - 1) else 0) + crossingsAfter(index) + costInside(columns[index])

    private fun crossingsAfter(index: Int): Long = crossings(columns[index].map { spot -> spot.after.map { it.position } }) * CROSSING

    /** An arrow inside a column is best as a short one, down to the next box. */
    private fun costInside(column: List<Spot>): Long = column.sumOf { spot ->
        spot.inside.sumOf { target ->
            val between = (min(spot.position, target.position) + 1 until max(spot.position, target.position)).sumOf { if (column[it].box == null) 1L else 3L }
            between * CROSSING + if (target.position < spot.position) CROSSING / 2 else 0
        }
    }

    // How high

    /** Moves everything as near to what it is joined to as the order allows. */
    private fun align() {
        for (column in columns) {
            var y = 0.0
            column.forEachIndexed { index, spot ->
                if (index > 0) y += distance(column[index - 1], spot)
                spot.y = y
            }
            column.forEach { it.y -= y / 2 }
        }
        for (round in 0 until ALIGN_ROUNDS) {
            checkCanceled()
            val isForward = round % 2 == 0
            // First roughly in one direction at a time, then between both sides.
            val isFine = round >= ROUGH_ROUNDS
            for (column in if (isForward) columns else columns.asReversed()) {
                for (spot in column) {
                    val neighbours = if (isFine) spot.before + spot.after else if (isForward) spot.before else spot.after
                    spot.weight = 0.0
                    spot.wanted = 0.0
                    for (other in neighbours) {
                        // A long line looks best without a bend.
                        val weight = if (spot.box == null && other.box == null) 8.0 else if (spot.box == null || other.box == null) 2.0 else 1.0
                        spot.weight += weight
                        spot.wanted += weight * other.y
                    }
                    // What an arrow leads down to stays right below.
                    for (other in spot.inside + spot.insideFrom) if (abs(other.position - spot.position) == 1) {
                        spot.weight += 0.5
                        spot.wanted += 0.5 * if (other.position < spot.position) other.y + distance(other, spot) else other.y - distance(spot, other)
                    }
                    if (spot.weight > 0) spot.wanted /= spot.weight else {
                        spot.weight = 0.01
                        spot.wanted = spot.y
                    }
                }
                val places = settle(column.doubles { it.wanted }, column.doubles { it.weight }, column.zipWithNext(::distance).toDoubleArray())
                column.forEachIndexed { index, spot -> spot.y = places[index] }
            }
        }
    }

    /** An arrow that is nearly level looks like a mistake. */
    private fun level(isForward: Boolean) {
        for (column in if (isForward) columns else columns.asReversed()) for (spot in column) {
            val nearest = (if (isForward) spot.before else spot.after).minByOrNull { abs(it.y - spot.y) }?.takeIf { abs(it.y - spot.y) < gaps.nearlyLevel } ?: continue
            val lowest = column.getOrNull(spot.position - 1)?.let { it.y + distance(it, spot) } ?: Double.NEGATIVE_INFINITY
            val highest = column.getOrNull(spot.position + 1)?.let { it.y - distance(spot, it) } ?: Double.POSITIVE_INFINITY
            if (nearest.y in lowest..highest) spot.y = nearest.y
        }
    }

    /** Takes the bends out of long lines, as far as there is room to. */
    private fun straighten() {
        val done = HashSet<Spot>()
        for (way in ways.values) {
            val line = way.filter { it.box == null }
            if (line.isEmpty() || !line.all(done::add)) continue
            var lowest = Double.NEGATIVE_INFINITY
            var highest = Double.POSITIVE_INFINITY
            for (spot in line) {
                val column = columns[spot.column]
                column.getOrNull(spot.position - 1)?.let { lowest = max(lowest, it.y + distance(it, spot)) }
                column.getOrNull(spot.position + 1)?.let { highest = min(highest, it.y - distance(spot, it)) }
            }
            if (lowest > highest) continue
            // Level with one of its ends if that is possible.
            val wanted = listOf(way.first().y, way.last().y).firstOrNull { it in lowest..highest } ?: line.map { it.y }.average()
            for (spot in line) spot.y = wanted.coerceIn(lowest, highest)
        }
    }

    private inline fun List<Spot>.doubles(value: (Spot) -> Double) = DoubleArray(size) { value(this[it]) }

    private fun distance(above: Spot, below: Spot): Double = above.below + below.above + when {
        above.box == null && below.box == null -> gaps.besideLine * 0.8
        above.box == null || below.box == null -> gaps.besideLine
        below in above.inside || above in below.inside -> gaps.betweenJoined
        else -> gaps.betweenBoxes
    }

    private companion object {
        const val SWEEPS = 24
        const val MOST_MOVES = 12
        const val SMALL = 60
        const val CROSSING = 4L
        const val ROUGH_ROUNDS = 8
        const val ALIGN_ROUNDS = 28
    }
}
