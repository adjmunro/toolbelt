package nz.adjmunro.toolbelt.gradlemodel

import com.intellij.openapi.progress.ProgressManager
import java.util.BitSet

/** From one number to another. */
internal data class Edge(val from: Int, val to: Int)

/**
 * Those of [candidates] that say something new: whose end can't be reached from their start through any of [known] or of
 * the other candidates. For a chain that is given with every shortcut through it, the links of the chain are left.
 *
 * [candidates] has the ends for each start, as there can be hundreds of thousands. In a circle several answers are right,
 * and the lowest numbers go first.
 */
internal fun unexplained(size: Int, known: Collection<Edge>, candidates: Map<Int, BitSet>): List<Edge> {
    val given = Array(size) { BitSet(size) }
    for ((from, to) in known) given[from].set(to)
    val next = Array(size) { given[it].clone() as BitSet }
    for ((from, ends) in candidates) next[from].or(ends)
    // Taking out an edge that isn't needed changes nothing about what can be reached, so this stays right to the end.
    val reach = arrayOfNulls<BitSet>(size)
    fun reachOf(start: Int): BitSet = reach[start] ?: reachable(next, start).also { reach[start] = it }

    val found = ArrayList<Edge>()
    for (from in candidates.keys.sorted()) {
        ProgressManager.checkCanceled()
        val isInCircle = reachOf(from)[from]
        val throughOthers = BitSet(size)
        if (!isInCircle) next[from].stream().forEach { throughOthers.or(reachOf(it)) }
        val ends = candidates.getValue(from).clone() as BitSet
        ends.andNot(given[from])
        for (to in ends.stream()) {
            val isExplained = if (!isInCircle && !reachOf(to)[to]) throughOthers[to] else {
                // Here a way round could lead through this very edge, or through one that has gone. So take it out and look.
                next[from].clear(to)
                reachable(next, from)[to].also { if (!it) next[from].set(to) }
            }
            if (isExplained) next[from].clear(to) else found += Edge(from, to)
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
