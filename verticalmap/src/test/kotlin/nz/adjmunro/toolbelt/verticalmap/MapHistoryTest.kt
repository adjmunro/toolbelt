package nz.adjmunro.toolbelt.verticalmap

import junit.framework.TestCase

class MapHistoryTest : TestCase() {
    private fun MapHistory<String>.all(): List<String> {
        while (canGo(-1)) go(-1)
        return generateSequence(current) { if (canGo(1)) { go(1); current } else null }.toList()
    }

    fun `test it goes back and forward, and no further`() {
        val history = MapHistory<String>(5)
        assertNull(history.current)
        assertFalse(history.canGo(-1) || history.canGo(1))
        listOf("a", "b", "c").forEach(history::add)
        history.go(-2)
        assertEquals("a", history.current)
        history.go(-1)
        assertEquals("there is nothing before that", "a", history.current)
        history.go(1)
        assertEquals("b", history.current)
    }

    fun `test a new one ends what was ahead, and another takes the place of the current one`() {
        val history = MapHistory<String>(5)
        listOf("a", "b", "c").forEach(history::add)
        history.go(-1)
        history.replaceCurrent("B")
        history.add("d")
        assertEquals(listOf("a", "B", "d"), history.all())
    }

    fun `test it forgets the oldest once there are too many`() {
        val history = MapHistory<String>(3)
        ('a'..'g').forEach { history.add(it.toString()) }
        assertEquals("g", history.current)
        assertEquals(listOf("e", "f", "g"), history.all())
        history.clear()
        assertNull(history.current)
    }
}
