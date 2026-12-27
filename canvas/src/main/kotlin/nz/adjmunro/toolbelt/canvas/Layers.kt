package nz.adjmunro.toolbelt.canvas

// The parts of laying out boxes in columns that don't depend on what the boxes are.

/**
 * How often the lines between two columns cross each other. [ends] has a list for each spot in the first column, from top
 * to bottom, with the places in the second column that its lines go to.
 */
fun crossings(ends: List<List<Int>>): Long {
    val all = ends.flatMap { it.sorted() }
    if (all.isEmpty()) return 0
    // Counts for each line those before it that end further down.
    val tree = IntArray(all.max() + 2)
    var crossings = 0L
    all.forEachIndexed { index, end ->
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

/**
 * The nearest places to those that are [wanted], one below the other, with everything in order and at least as far apart as
 * [distances] says. That has an entry for each neighbour of the one before it. Where two want the same place, the one with
 * more [weights] gets nearer to it.
 */
fun settle(wanted: DoubleArray, weights: DoubleArray, distances: DoubleArray): DoubleArray {
    // Without the distances the rest is to find the nearest numbers that never go down. Neighbours that want to pass
    // each other end up together, at what is best for all of them.
    class Group(var sum: Double, var weight: Double, var count: Int) {
        val y get() = sum / weight
    }
    val offsets = DoubleArray(wanted.size)
    val groups = ArrayList<Group>()
    for (index in wanted.indices) {
        if (index > 0) offsets[index] = offsets[index - 1] + distances[index - 1]
        groups += Group((wanted[index] - offsets[index]) * weights[index], weights[index], 1)
        while (groups.size > 1 && groups[groups.size - 2].y > groups.last().y) {
            val last = groups.removeLast()
            groups.last().apply { sum += last.sum; weight += last.weight; count += last.count }
        }
    }
    var index = 0
    for (group in groups) repeat(group.count) { offsets[index] += group.y; index++ }
    return offsets
}
