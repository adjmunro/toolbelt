package nz.adjmunro.toolbelt.gradlemodel

import junit.framework.TestCase
import java.util.BitSet
import kotlin.random.Random

/** What is left of everything a module can use, once it is clear what comes through what. */
class UnexplainedTest : TestCase() {
    fun `test in a circle nothing gets lost`() {
        // 1 and 2 need each other, and 0 can use both. Either way in will do.
        val all = listOf(Edge(0, 1), Edge(0, 2), Edge(1, 2), Edge(2, 1))
        val left = unexplained(3, emptyList(), all)
        assertEquals(reached(3, all), reached(3, left))
        assertEquals(3, left.size)
    }

    fun `test the same can be reached as before, with nothing to spare`() {
        val random = Random(262)
        repeat(300) { round ->
            val size = random.nextInt(2, 9)
            // Every third round may have circles.
            fun edges(count: Int) = List(count) { Edge(random.nextInt(size), random.nextInt(size)) }
                .filter { if (round % 3 == 0) it.from != it.to else it.from < it.to }.distinct()
            val known = edges(random.nextInt(6))
            val candidates = edges(random.nextInt(14))
            val left = unexplained(size, known, candidates)

            val all = known + candidates
            val why = "known $known, candidates $candidates, left $left"
            assertEquals(why, reached(size, all), reached(size, known + left))
            assertTrue(why, left.all { it in candidates && it !in known })
            for (edge in left) assertFalse("$edge is explained: $why", reached(size, known + left - edge) == reached(size, all))
        }
    }

    private fun unexplained(size: Int, known: List<Edge>, candidates: List<Edge>): List<Edge> =
        unexplained(size, known, candidates.groupBy({ it.from }, { it.to }).mapValues { (_, ends) -> BitSet().apply { ends.forEach(::set) } })

    private fun reached(size: Int, edges: List<Edge>): List<Set<Int>> = (0 until size).map { start ->
        val found = HashSet<Int>()
        val open = ArrayDeque(listOf(start))
        while (open.isNotEmpty()) {
            val node = open.removeFirst()
            for (edge in edges) if (edge.from == node && found.add(edge.to)) open += edge.to
        }
        found
    }
}
