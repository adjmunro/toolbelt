package nz.adjmunro.toolbelt.modulemap

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** How big a box has to be for its label. */
internal data class Size(val width: Int, val height: Int)

/** From one box to another, by their place in the list. */
internal data class Link(
    val from: Int,
    val to: Int,
    /** Lines of the same kind to the same box share the last part of the way. */
    val kind: Int = 0,
)

internal data class Bounds(val x: Double, val y: Double, val width: Double, val height: Double) {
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
internal data class Curve(
    val x1: Double, val y1: Double, val cx1: Double, val cy1: Double, val cx2: Double, val cy2: Double, val x2: Double, val y2: Double,
) {
    val bounds: Bounds
        get() {
            val (left, top) = minOf(minOf(x1, cx1), minOf(cx2, x2)) to min(y1, y2)
            return Bounds(left, top, maxOf(maxOf(x1, cx1), maxOf(cx2, x2)) - left, max(y1, y2) - top)
        }

    fun reversed() = Curve(x2, y2, cx2, cy2, cx1, cy1, x1, y1)
}

/** The way an arrow takes, from its start to its tip. */
internal typealias Route = List<Curve>

internal class MapLayout(val boxes: List<Bounds>, val routes: List<Route>) {
    val bounds: Bounds? = boxes.reduceOrNull(Bounds::union)
}

/** Room around things, for a [scale] of 1. */
internal class Spacing(private val scale: Double = 1.0) {
    val betweenBoxes get() = 10 * scale
    val betweenLines get() = 5 * scale
    val betweenParts get() = 44 * scale
    val columnGap get() = 56 * scale
    val widestColumnGap get() = 360 * scale
    val narrowestRow get() = 900 * scale
}

/**
 * Puts each box to the left of those it has links to, in columns, with few crossings. Boxes without a link are in rows
 * below. The same input always gives the same map. The last [late] boxes have no links, and move none of the others.
 *
 * It is the usual way to draw layers, first described by Sugiyama, Tagawa and Toda in 1981: break the circles, give each
 * box a column, order the columns, then line things up.
 */
internal fun layOut(sizes: List<Size>, links: List<Link>, spacing: Spacing = Spacing(), late: Int = 0, checkCanceled: () -> Unit = {}): MapLayout {
    val boxes = arrayOfNulls<Bounds>(sizes.size)
    val routes = arrayOfNulls<Route>(links.size)
    val (joined, single) = connectedParts(sizes.size, links.filter { it.from != it.to }).partition { it.size > 1 }
    val loose = single.map { it.single() }.sorted()

    var y = 0.0
    var x = 0.0
    var rowHeight = 0.0
    fun nextRow() {
        if (rowHeight > 0) y += rowHeight + spacing.betweenParts
        x = 0.0
        rowHeight = 0.0
    }
    val linksOf = HashMap<Int, MutableList<Int>>()
    val partOf = IntArray(sizes.size) { -1 }
    joined.forEachIndexed { part, members -> members.forEach { partOf[it] = part } }
    // In an order of their own, so that it doesn't matter in which they were found.
    for (index in links.indices.sortedWith(compareBy({ links[it].from }, { links[it].to }, { links[it].kind }))) {
        if (links[index].from != links[index].to) linksOf.getOrPut(partOf[links[index].from], ::ArrayList) += index
    }
    val placedParts = joined.mapIndexed { part, members -> LayeredPart(sizes, members, linksOf.getValue(part).map(links::get), spacing, checkCanceled).place() }

    // Wide enough for the widest part, and else for everything to be wider than it is high, as the window is.
    fun widthFor(areas: List<Double>) = max(spacing.narrowestRow, sqrt(areas.sum() * WIDE))
    val width = max(placedParts.maxOfOrNull { it.width } ?: 0.0, widthFor(placedParts.map { (it.width + spacing.betweenParts) * (it.height + spacing.betweenParts) }))
    for ((part, placed) in placedParts.withIndex()) {
        if (x > 0 && x + placed.width > width) nextRow()
        for ((member, box) in placed.boxes) boxes[member] = box.copy(x = box.x + x, y = box.y + y)
        for ((index, route) in linksOf.getValue(part).zip(placed.routes)) routes[index] = route.map { it.movedBy(x, y) }
        x += placed.width + spacing.betweenParts
        rowHeight = max(rowHeight, placed.height)
    }
    nextRow()

    // Along each row first, as a text is read.
    fun block(members: List<Int>) {
        if (members.isEmpty()) return
        val cell = members.maxOf { sizes[it].width } + spacing.betweenBoxes * 2
        val height = members.maxOf { sizes[it].height } + spacing.betweenBoxes
        val columns = max(1, (max(if (placedParts.isEmpty()) 0.0 else width, widthFor(members.map { cell * height })) / cell).toInt())
        members.forEachIndexed { index, member ->
            val size = sizes[member]
            boxes[member] = Bounds(index % columns * cell, y + index / columns * height, size.width.toDouble(), size.height.toDouble())
        }
        y += (members.size + columns - 1) / columns * height
    }
    val firstLate = sizes.size - late
    block(loose.filter { it < firstLate })
    block(loose.filter { it >= firstLate })
    return MapLayout(boxes.map { it!! }, routes.map { it.orEmpty() })
}

/** How many times wider than high the map should be, if there is a choice. */
private const val WIDE = 2.5

/** The way for an arrow that had no say in where the boxes are, so it goes straight there. */
internal fun directRoute(from: Bounds, to: Bounds): Route = listOf(
    when {
        to.x >= from.right -> across(from.right, from.centerY, to.x, to.centerY)
        to.right <= from.x -> across(from.x, from.centerY, to.right, to.centerY)
        // One above the other. Out and back in on the same side.
        else -> {
            val out = max(from.right, to.right) + min(80.0, 16 + abs(from.centerY - to.centerY) / 4)
            Curve(from.right, from.centerY, out, from.centerY, out, to.centerY, to.right, to.centerY)
        }
    },
)

private fun across(x1: Double, y1: Double, x2: Double, y2: Double): Curve {
    val middle = (x1 + x2) / 2
    return Curve(x1, y1, middle, y1, middle, y2, x2, y2)
}

private fun Curve.movedBy(x: Double, y: Double) = Curve(x1 + x, y1 + y, cx1 + x, cy1 + y, cx2 + x, cy2 + y, x2 + x, y2 + y)

/** Boxes that hang together, the biggest group first. */
private fun connectedParts(size: Int, links: List<Link>): List<List<Int>> {
    val parent = IntArray(size) { it }
    fun rootOf(node: Int): Int {
        var root = node
        while (parent[root] != root) {
            parent[root] = parent[parent[root]]
            root = parent[root]
        }
        return root
    }
    for (link in links) parent[rootOf(link.from)] = rootOf(link.to)
    return (0 until size).groupBy(::rootOf).values.sortedWith(compareBy({ -it.size }, { it.first() }))
}

private class PlacedPart(val boxes: Map<Int, Bounds>, val routes: List<Route>, val width: Double, val height: Double)

/** Boxes that all hang together. */
private class LayeredPart(
    private val sizes: List<Size>,
    private val members: List<Int>,
    private val links: List<Link>,
    private val spacing: Spacing,
    private val checkCanceled: () -> Unit,
) {
    /** A box, or the place where a line crosses a column. */
    private class Spot(val box: Int?, val column: Int, val height: Double) {
        val before = ArrayList<Spot>()
        val after = ArrayList<Spot>()
        var position = 0
        var y = 0.0
        var wanted = 0.0
        var weight = 0.0
    }

    /** Lines that share their last part. */
    private data class Bundle(val end: Int, val kind: Int, val isTurned: Boolean)

    fun place(): PlacedPart {
        val turned = circleClosers()
        val columnOf = columns(turned)
        val boxSpots = members.associateWith { Spot(it, columnOf.getValue(it), sizes[it].height.toDouble()) }
        val columns = List(columnOf.values.max() + 1) { ArrayList<Spot>() }
        for (spot in boxSpots.values) columns[spot.column] += spot

        val crossings = HashMap<Pair<Bundle, Int>, Spot>()
        val joined = HashSet<Pair<Spot, Spot>>()
        fun join(first: Spot, second: Spot) {
            if (!joined.add(first to second)) return
            first.after += second
            second.before += first
        }
        val ways = links.map { link ->
            val isTurned = link in turned
            val (start, end) = if (isTurned) link.to to link.from else link.from to link.to
            val bundle = Bundle(end, link.kind, isTurned)
            val way = arrayListOf(boxSpots.getValue(start))
            for (column in columnOf.getValue(start) + 1 until columnOf.getValue(end)) {
                way += crossings.getOrPut(bundle to column) { Spot(null, column, 0.0).also { columns[column] += it } }
            }
            way += boxSpots.getValue(end)
            way.zipWithNext(::join)
            way
        }

        order(columns)
        align(columns)
        val left = DoubleArray(columns.size)
        val right = DoubleArray(columns.size)
        var x = 0.0
        columns.forEachIndexed { index, column ->
            left[index] = x
            right[index] = x + (column.maxOfOrNull { spot -> spot.box?.let { sizes[it].width } ?: 0 } ?: 0)
            // Where the lines go far up or down they need more room, or they would be next to upright.
            val steepness = column.flatMap { spot -> spot.after.map { abs(it.y - spot.y) } }.let { if (it.isEmpty()) 0.0 else it.average() }
            x = right[index] + min(spacing.widestColumnGap, spacing.columnGap + steepness * 0.35)
        }
        val top = columns.minOf { column -> column.minOf { it.y - it.height / 2 } }
        val bottom = columns.maxOf { column -> column.maxOf { it.y + it.height / 2 } }

        val boxes = boxSpots.mapValues { (box, spot) ->
            Bounds(left[spot.column], spot.y - spot.height / 2 - top, sizes[box].width.toDouble(), spot.height)
        }
        fun startOf(spot: Spot) = spot.box?.let { boxes.getValue(it).right } ?: left[spot.column]
        val routes = links.zip(ways) { link, way ->
            val route = way.zipWithNext().flatMap { (from, to) ->
                val (fromY, toY) = from.y - top to to.y - top
                listOfNotNull(
                    // Along the column first. Everything in it is above or below.
                    if (startOf(from) < right[from.column]) across(startOf(from), fromY, right[from.column], fromY) else null,
                    across(right[from.column], fromY, left[to.column], toY),
                )
            }
            if (link in turned) route.asReversed().map { it.reversed() } else route
        }
        return PlacedPart(boxes, routes, right.last(), bottom - top)
    }

    /** Links that lead back to where they came from. Turned round, the rest has no circles. */
    private fun circleClosers(): Set<Link> {
        val outgoing = links.groupBy { it.from }
        val targets = links.mapTo(HashSet()) { it.to }
        val closers = HashSet<Link>()
        val open = HashSet<Int>()
        val done = HashSet<Int>()
        // Those that nothing needs first, as an app belongs on the left.
        for (start in members.sortedBy { it in targets }) {
            if (start in done) continue
            // Not recursive, as a chain can be longer than the stack is deep.
            val path = ArrayList<Pair<Int, Iterator<Link>>>()
            fun enter(node: Int) {
                open += node
                path += node to outgoing[node].orEmpty().iterator()
            }
            enter(start)
            while (path.isNotEmpty()) {
                val (node, rest) = path.last()
                if (!rest.hasNext()) {
                    open -= node
                    done += node
                    path.removeLast()
                    continue
                }
                val link = rest.next()
                if (link.to in open) closers += link else if (link.to !in done) enter(link.to)
            }
        }
        return closers
    }

    /** One more than the last of those that need it. What nothing needs is next to the first thing it needs itself. */
    private fun columns(turned: Set<Link>): Map<Int, Int> {
        val next = HashMap<Int, MutableSet<Int>>()
        for (link in links) if (link in turned) next.getOrPut(link.to, ::LinkedHashSet) += link.from else next.getOrPut(link.from, ::LinkedHashSet) += link.to
        val waitingFor = HashMap<Int, Int>()
        for (targets in next.values) for (target in targets) waitingFor.merge(target, 1, Int::plus)
        val column = members.associateWithTo(HashMap()) { 0 }
        val ready = ArrayDeque(members.filter { it !in waitingFor })
        while (ready.isNotEmpty()) {
            val node = ready.removeFirst()
            for (target in next[node].orEmpty()) {
                column[target] = max(column.getValue(target), column.getValue(node) + 1)
                if (waitingFor.merge(target, -1, Int::plus) == 0) ready += target
            }
        }
        for (start in members) if (start !in waitingFor) next[start]?.let { targets -> column[start] = targets.minOf(column::getValue) - 1 }
        return column
    }

    /** Sorts each column by where the neighbours are, back and forth, and keeps the order with the fewest crossings. */
    private fun order(columns: List<MutableList<Spot>>) {
        fun number(column: List<Spot>) = column.forEachIndexed { index, spot -> spot.position = index }
        columns.forEach(::number)
        var best = columns.map { it.toList() }
        var fewest = Long.MAX_VALUE
        var sinceBest = 0
        for (round in 0 until MOST_ROUNDS) {
            checkCanceled()
            val isForward = round % 2 == 0
            for (column in if (isForward) columns.drop(1) else columns.asReversed().drop(1)) {
                for (spot in column) {
                    val neighbours = if (isForward) spot.before else spot.after
                    spot.wanted = if (neighbours.isEmpty()) spot.position.toDouble() else neighbours.sumOf { it.position }.toDouble() / neighbours.size
                }
                column.sortBy { it.wanted }
                number(column)
            }
            val crossings = columns.dropLast(1).sumOf(::crossingsAfter)
            if (crossings < fewest) {
                fewest = crossings
                best = columns.map { it.toList() }
                sinceBest = 0
            } else if (++sinceBest == ROUNDS_WITHOUT_GAIN) break
            if (crossings == 0L) break
        }
        columns.zip(best) { column, order ->
            column.clear()
            column += order
            number(column)
        }
    }

    /** How often the lines from [column] to the next one cross each other. */
    private fun crossingsAfter(column: List<Spot>): Long {
        val ends = column.flatMap { spot -> spot.after.map { it.position }.sorted() }
        if (ends.isEmpty()) return 0
        // Counts for each line those before it that end further down.
        val tree = IntArray(ends.max() + 2)
        var crossings = 0L
        ends.forEachIndexed { index, end ->
            var node = end + 1
            var upTo = 0
            while (node > 0) {
                upTo += tree[node]
                node -= node and -node
            }
            crossings += index - upTo
            node = end + 1
            while (node < tree.size) {
                tree[node]++
                node += node and -node
            }
        }
        return crossings
    }

    /** Moves everything as near to what it is joined to as the order allows. */
    private fun align(columns: List<List<Spot>>) {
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
                    if (spot.weight > 0) spot.wanted /= spot.weight else {
                        spot.weight = 0.01
                        spot.wanted = spot.y
                    }
                }
                settle(column)
            }
        }
    }

    /** The nearest places to those that are wanted, with everything in order and at its distance. */
    private fun settle(column: List<Spot>) {
        // Without the distances the rest is to find the nearest numbers that never go down. Neighbours that want to pass
        // each other end up together, at what is best for all of them.
        class Group(var sum: Double, var weight: Double, var count: Int) {
            val y get() = sum / weight
        }
        val offsets = DoubleArray(column.size)
        val groups = ArrayList<Group>()
        column.forEachIndexed { index, spot ->
            if (index > 0) offsets[index] = offsets[index - 1] + distance(column[index - 1], spot)
            groups += Group((spot.wanted - offsets[index]) * spot.weight, spot.weight, 1)
            while (groups.size > 1 && groups[groups.size - 2].y > groups.last().y) {
                val last = groups.removeLast()
                groups.last().apply { sum += last.sum; weight += last.weight; count += last.count }
            }
        }
        var index = 0
        for (group in groups) repeat(group.count) { column[index].y = group.y + offsets[index]; index++ }
    }

    private fun distance(above: Spot, below: Spot): Double =
        (above.height + below.height) / 2 + if (above.box != null && below.box != null) spacing.betweenBoxes else spacing.betweenLines

    private companion object {
        const val MOST_ROUNDS = 40
        const val ROUNDS_WITHOUT_GAIN = 8
        const val ROUGH_ROUNDS = 8
        const val ALIGN_ROUNDS = 28
    }
}
