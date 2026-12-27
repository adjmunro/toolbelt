package nz.adjmunro.toolbelt.modulemap

import junit.framework.TestCase
import nz.adjmunro.toolbelt.canvas.Bounds
import nz.adjmunro.toolbelt.canvas.Curve
import kotlin.random.Random

/** Where the boxes go. */
class MapLayoutTest : TestCase() {
    private val size = Size(100, 24)

    private fun layOut(boxes: Int, vararg links: Pair<Int, Int>) = layOut(List(boxes) { size }, links.map { Link(it.first, it.second) })

    private fun big(random: Random, boxes: Int = 120): Pair<List<Size>, List<Link>> {
        val links = List(boxes * 3) { random.nextInt(boxes) to random.nextInt(boxes) }.filter { it.first < it.second }.distinct()
        return List(boxes) { Size(random.nextInt(40, 200), 24) } to links.map { Link(it.first, it.second, it.first % 2) }
    }

    private fun Bounds.overlaps(other: Bounds) = x < other.right && other.x < right && y < other.bottom && other.y < bottom

    fun `test everything is to the right of what needs it`() {
        repeat(20) { seed ->
            val (sizes, links) = big(Random(seed))
            val boxes = layOut(sizes, links).boxes
            for (link in links) assertTrue("$link", boxes[link.from].right < boxes[link.to].x)
        }
    }

    fun `test no box is on another, and each has its size`() {
        repeat(20) { seed ->
            val (sizes, links) = big(Random(seed))
            val boxes = layOut(sizes, links).boxes
            assertEquals(sizes, boxes.map { Size(it.width.toInt(), it.height.toInt()) })
            for (a in boxes.indices) for (b in 0 until a) assertFalse("$a and $b", boxes[a].overlaps(boxes[b]))
        }
    }

    fun `test each arrow goes from the edge of one box to the edge of the other without a gap`() {
        val (sizes, links) = big(Random(1))
        // A circle, so that some lead back to the left.
        val all = links + links.take(3).map { Link(it.to, it.from) }
        val layout = layOut(sizes, all)
        for ((link, route) in all.zip(layout.routes)) {
            val (from, to) = layout.boxes[link.from] to layout.boxes[link.to]
            assertTrue("$link starts at its box", route.first().run { y1 == from.centerY && (x1 == from.right || x1 == from.x) })
            assertTrue("$link ends at the other", route.last().run { y2 == to.centerY && (x2 == to.x || x2 == to.right) })
            route.zipWithNext { a, b -> assertEquals("$link has a gap", a.x2 to a.y2, b.x1 to b.y1) }
        }
    }

    fun `test an arrow goes around the boxes in between`() {
        val layout = layOut(4, 0 to 1, 1 to 2, 2 to 3, 0 to 3)
        val route = layout.routes.last()
        for (box in listOf(layout.boxes[1], layout.boxes[2])) for (curve in route) for (step in 0..50) {
            val (x, y) = curve.at(step / 50.0)
            assertFalse("$curve runs through $box", x > box.x && x < box.right && y > box.y && y < box.bottom)
        }
    }

    private fun Curve.at(t: Double): Pair<Double, Double> {
        fun between(a: Double, b: Double, c: Double, d: Double) = (1 - t).let { u -> u * u * u * a + 3 * u * u * t * b + 3 * u * t * t * c + t * t * t * d }
        return between(x1, cx1, cx2, x2) to between(y1, cy1, cy2, y2)
    }

    fun `test circles`() {
        // Two that need each other, one that needs itself, and a big one with a way in.
        val layout = layOut(7, 0 to 1, 1 to 0, 2 to 2, 3 to 4, 4 to 5, 5 to 6, 6 to 4)
        assertEquals(7, layout.boxes.size)
        for (a in 0 until 7) for (b in 0 until a) assertFalse("$a and $b", layout.boxes[a].overlaps(layout.boxes[b]))
        assertTrue(layout.boxes[3].right < layout.boxes[4].x)
        val back = layout.routes.last()
        assertTrue("the last one leads back to the left", back.first().x1 > back.last().x2)
        assertEquals("the one to itself isn't drawn", emptyList<Curve>(), layout.routes[2])
    }

    fun `test the same modules give the same map`() {
        val (sizes, links) = big(Random(7))
        val (first, second) = layOut(sizes, links) to layOut(sizes, links)
        assertEquals(first.boxes, second.boxes)
        assertEquals(first.routes, second.routes)
        assertEquals("whatever order the arrows come in", first.boxes, layOut(sizes, links.shuffled(Random(3))).boxes)
    }

    fun `test arrows that can be drawn without crossing are`() {
        // The order of the right side has to be turned round.
        val boxes = layOut(6, 0 to 5, 1 to 4, 2 to 3).boxes
        val parts = listOf(0 to 5, 1 to 4, 2 to 3)
        for ((from, to) in parts) assertEquals(boxes[from].centerY, boxes[to].centerY, 0.5)

        val joined = layOut(8, 0 to 1, 0 to 2, 0 to 3, 1 to 7, 2 to 6, 3 to 5, 4 to 5).boxes
        val left = listOf(1, 2, 3).sortedBy { joined[it].y }
        val right = listOf(7, 6, 5).sortedBy { joined[it].y }
        assertEquals(left.map { mapOf(1 to 7, 2 to 6, 3 to 5)[it] }, right)
    }

    fun `test unconnected boxes are in a block below the rest`() {
        val layout = layOut(9, 1 to 7, 7 to 8)
        val connected = listOf(1, 7, 8)
        val bottom = connected.maxOf { layout.boxes[it].bottom }
        val loose = (0 until 9) - connected.toSet()
        for (box in loose) assertTrue("$box", layout.boxes[box].y > bottom)
        assertEquals("read like a text", loose, loose.sortedWith(compareBy({ layout.boxes[it].y }, { layout.boxes[it].x })))
    }

    fun `test boxes that come late move nothing, however wide they are`() {
        val before = layOut(30, 0 to 1).boxes
        val wide = List(30) { size } + List(3) { Size(400, 24) }
        val after = layOut(wide, listOf(Link(0, 1)), late = 3).boxes
        assertEquals(before, after.take(30))
        for (late in after.drop(30)) assertTrue(after.none { it != late && it.overlaps(late) })
    }

    fun `test many small groups use the width there is`() {
        val pairs = layOut(80, *Array(40) { it * 2 to it * 2 + 1 }).bounds!!
        assertTrue("${pairs.width} x ${pairs.height}", pairs.width > pairs.height)
        val loose = layOut(400).bounds!!
        assertTrue("${loose.width} x ${loose.height}", loose.width > loose.height)
    }

    fun `test a chain longer than the stack is deep, and nothing at all`() {
        val layout = layOut(3000, *Array(2999) { it to it + 1 })
        assertEquals(layout.boxes.map { it.x }, layout.boxes.map { it.x }.sorted())
        assertNull(layOut(0).bounds)
    }

    fun `test an arrow between boxes above each other leaves the way it comes back`() {
        val (above, below) = Bounds(0.0, 0.0, 100.0, 24.0) to Bounds(0.0, 60.0, 80.0, 24.0)
        val curve = directRoute(above, below).single()
        assertEquals(listOf(above.right, above.centerY, below.right, below.centerY), listOf(curve.x1, curve.y1, curve.x2, curve.y2))
        assertTrue(curve.cx1 > above.right && curve.cx2 > below.right)
    }
}
