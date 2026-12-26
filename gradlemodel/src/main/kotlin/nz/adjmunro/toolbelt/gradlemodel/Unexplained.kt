package nz.adjmunro.toolbelt.gradlemodel

import com.intellij.openapi.progress.ProgressManager
import java.util.BitSet

/** From one number to another. */
internal data class Edge(val from: Int, val to: Int)

/**
 * Those of [candidates] that say something new: whose end can't be reached from their start through any of [known] or of
 * the other candidates. For a chain that is given with every shortcut through it, the links of the chain are left.
 *
 * Numbers go up to [size]. In a circle several answers are right, and the order of [candidates] decides.
 */
internal fun unexplained(size: Int, known: Collection<Edge>, candidates: Collection<Edge>): List<Edge> {
    val next = Array(size) { BitSet() }
    for ((from, to) in known) next[from].set(to)
    for ((from, to) in candidates) next[from].set(to)
    // Taking out an edge that isn't needed changes nothing about what can be reached, so this stays right to the end.
    val reach = arrayOfNulls<BitSet>(size)
    fun reachOf(start: Int): BitSet = reach[start] ?: reachable(next, start).also { reach[start] = it }

    val given = known.toHashSet()
    val found = ArrayList<Edge>()
    for ((from, edges) in candidates.toSet().minus(given).groupBy { it.from }) {
        ProgressManager.checkCanceled()
        val isInCircle = reachOf(from)[from]
        val throughOthers = BitSet()
        if (!isInCircle) next[from].stream().forEach { throughOthers.or(reachOf(it)) }
        for (edge in edges) {
            val isExplained = if (!isInCircle && !reachOf(edge.to)[edge.to]) throughOthers[edge.to] else {
                // Here a way round could lead through this very edge, or through one that has gone. So take it out and look.
                next[from].clear(edge.to)
                reachable(next, from)[edge.to].also { if (!it) next[from].set(edge.to) }
            }
            if (isExplained) next[from].clear(edge.to) else found += edge
        }
    }
    return found
}

/** What [start] leads to. That is only [start] itself if it is in a circle. */
private fun reachable(next: Array<BitSet>, start: Int): BitSet {
    val found = BitSet()
    val open = next[start].clone() as BitSet
    while (true) {
        val node = open.nextSetBit(0)
        if (node < 0) return found
        open.clear(node)
        found.set(node)
        val more = next[node].clone() as BitSet
        more.andNot(found)
        open.or(more)
    }
}
