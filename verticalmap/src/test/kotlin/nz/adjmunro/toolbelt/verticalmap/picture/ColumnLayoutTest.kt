package nz.adjmunro.toolbelt.verticalmap.picture

import junit.framework.TestCase
import nz.adjmunro.toolbelt.canvas.Bounds
import nz.adjmunro.toolbelt.canvas.Curve
import nz.adjmunro.toolbelt.verticalmap.Part
import nz.adjmunro.toolbelt.verticalmap.Part.END
import nz.adjmunro.toolbelt.verticalmap.Part.MIDDLE
import nz.adjmunro.toolbelt.verticalmap.Part.UI
import nz.adjmunro.toolbelt.verticalmap.Part.VIEW_MODEL
import kotlin.math.abs
import kotlin.random.Random

/** Where the boxes and arrows go. */
class ColumnLayoutTest : TestCase() {
    private fun box(part: Part, height: Double = 40.0) = LayoutBox(part, 100.0, height, 12.0)

    private fun layOut(parts: List<Part>, vararg links: Pair<Int, Int>) = layOutColumns(parts.map { box(it) }, links.map { LayoutLink(it.first, it.second) })

    /** Boxes of every part with arrows mostly to the right, some inside a part, and a few back. */
    private fun big(random: Random, count: Int = 60): Pair<List<LayoutBox>, List<LayoutLink>> {
        val boxes = List(count) { LayoutBox(Part.entries[random.nextInt(4)], random.nextDouble(80.0, 220.0), random.nextDouble(24.0, 160.0), 12.0) }
        val links = List(count * 2) { LayoutLink(random.nextInt(count), random.nextInt(count), random.nextInt(2)) }
            .filter { it.from != it.to && (boxes[it.from].part <= boxes[it.to].part || random.nextInt(20) == 0) }.distinct()
        return boxes to links
    }

    private fun Bounds.overlaps(other: Bounds) = x < other.right && other.x < right && y < other.bottom && other.y < bottom

    private fun Curve.at(t: Double): Pair<Double, Double> {
        fun between(a: Double, b: Double, c: Double, d: Double) = (1 - t).let { u -> u * u * u * a + 3 * u * u * t * b + 3 * u * t * t * c + t * t * t * d }
        return between(x1, cx1, cx2, x2) to between(y1, cy1, cy2, y2)
    }

    private fun ColumnLayout.crossings(links: List<Pair<Int, Int>>): Int {
        val ends = links.map { (from, to) -> boxes[from].y to boxes[to].y }
        return ends.indices.sumOf { a -> (0 until a).count { b -> (ends[a].first - ends[b].first) * (ends[a].second - ends[b].second) < 0 } }
    }

    fun `test the parts are from left to right, and one without boxes takes no room`() {
        val layout = layOut(listOf(UI, VIEW_MODEL, MIDDLE, END), 0 to 1, 1 to 2, 2 to 3)
        assertEquals(layout.boxes, layout.boxes.sortedBy { it.x })
        assertEquals(listOf(UI, VIEW_MODEL, MIDDLE, END), layout.lanes.map { it.part })
        for ((lane, box) in layout.lanes.zip(layout.boxes)) assertTrue("$lane", box.x > lane.bounds.x && box.right < lane.bounds.right && box.y > lane.bounds.y && box.bottom < lane.bounds.bottom)
        layout.lanes.zipWithNext { a, b -> assertTrue("they don't touch", a.bounds.right < b.bounds.x) }

        val without = layOut(listOf(UI, END), 0 to 1)
        assertEquals(listOf(UI, END), without.lanes.map { it.part })
        assertTrue(without.lanes[1].bounds.x - without.lanes[0].bounds.right < 100)
    }

    fun `test domain and data has as many columns as the path is long`() {
        // A use case, a repository and its source. The other repository goes straight to the table, so it is next to that.
        val parts = listOf(VIEW_MODEL, MIDDLE, MIDDLE, MIDDLE, END, MIDDLE)
        val links = listOf(0 to 1, 1 to 2, 2 to 3, 3 to 4, 0 to 5, 5 to 4).map { LayoutLink(it.first, it.second) }
        assertEquals(listOf(0, 1, 2, 3, 4, 3), columnsOf(parts, links))
        val lanes = layOutColumns(parts.map { box(it) }, links).lanes
        assertEquals("three columns, but one heading", listOf(VIEW_MODEL, MIDDLE, END), lanes.map { it.part })
        assertTrue(lanes[1].bounds.width > 2.5 * lanes[0].bounds.width)
    }

    fun `test whatever calls something is to the left of it, inside domain and data too`() {
        repeat(20) { seed ->
            val random = Random(seed)
            val boxes = List(40) { box(if (it < 30) MIDDLE else END) }
            val links = List(80) { random.nextInt(40) to random.nextInt(40) }.filter { it.first < it.second && it.first < 30 }.map { LayoutLink(it.first, it.second) }.distinct()
            val layout = layOutColumns(boxes, links)
            for (link in links) if (boxes[link.from].part == MIDDLE || boxes[link.to].part == MIDDLE) assertTrue("$link", layout.boxes[link.from].right < layout.boxes[link.to].x)
        }
    }

    fun `test no box is on another, and none is too small for what is in it`() {
        repeat(30) { seed ->
            val (sizes, links) = big(Random(seed))
            val boxes = layOutColumns(sizes, links).boxes
            for ((size, box) in sizes.zip(boxes)) assertTrue(box.width >= size.width && abs(box.height - size.height) < 0.001)
            for (a in boxes.indices) for (b in 0 until a) assertFalse("$a and $b of $seed", boxes[a].overlaps(boxes[b]))
        }
    }

    fun `test each arrow goes from one box to the other without a gap, at the height of the titles`() {
        repeat(10) { seed ->
            val (sizes, links) = big(Random(seed))
            val layout = layOutColumns(sizes, links)
            for ((link, route) in links.zip(layout.routes)) {
                val (from, to) = layout.boxes[link.from] to layout.boxes[link.to]
                val (start, end) = route.first() to route.last()
                val isDown = route.size == 1 && start.x1 == start.x2 && start.cx1 == start.x1
                if (isDown) {
                    assertTrue("$link", start.y1 == from.bottom && end.y2 == to.y || start.y1 == from.y && end.y2 == to.bottom)
                } else {
                    // Where all other arrows begin at the right of a box, those that end there keep away from them.
                    val isBack = start.x1 == from.x && end.x2 == to.right
                    val isAround = start.x1 == from.right && end.x2 == to.right
                    fun isBelow(y: Double, box: Bounds) = y > box.y + 12 + 3 && y < box.bottom
                    fun isLevel(y: Double, box: Bounds) = abs(y - box.y - 12) < 0.001
                    assertTrue("$link starts at its box", (start.x1 == from.right || start.x1 == from.x) && if (isBack) isBelow(start.y1, from) else isLevel(start.y1, from))
                    assertTrue("$link ends at the other", (end.x2 == to.x || end.x2 == to.right) && if (isBack || isAround) isBelow(end.y2, to) else isLevel(end.y2, to))
                }
                route.zipWithNext { a, b -> assertTrue("$link has a gap", a.x2 == b.x1 && abs(a.y2 - b.y1) < 0.001) }
            }
        }
    }

    fun `test no arrow runs through a box`() {
        repeat(20) { seed ->
            val (sizes, links) = big(Random(seed), count = 25)
            val layout = layOutColumns(sizes, links)
            for ((link, route) in links.zip(layout.routes)) for (curve in route) for (step in 1..49) {
                val (x, y) = curve.at(step / 50.0)
                val hit = layout.boxes.indexOfFirst { x > it.x + 0.1 && x < it.right - 0.1 && y > it.y + 0.1 && y < it.bottom - 0.1 }
                assertTrue("$link of $seed runs through $hit", hit < 0)
            }
        }
    }

    fun `test an arrow inside a part leads down to the next box`() {
        // A screen with two composables in it, and another screen.
        val parts = listOf(UI, UI, UI, VIEW_MODEL)
        val layout = layOut(parts, 0 to 1, 0 to 3, 2 to 3)
        assertEquals("one column", 1, layout.boxes.take(3).map { it.x }.distinct().size)
        val curve = layout.routes[0].single()
        assertEquals("straight down", curve.x1, curve.x2)
        assertEquals(layout.boxes[0].bottom, curve.y1)
        assertEquals(layout.boxes[1].y, curve.y2)
    }

    fun `test an arrow to a box further down goes around those in between`() {
        // Two of the three can be next to it, one above and one below.
        val layout = layOut(listOf(UI, UI, UI, UI), 0 to 1, 0 to 2, 0 to 3)
        val around = layout.routes.map { it.single() }.single { it.x1 != it.cx1 }
        assertTrue("outside, where nothing else is", around.cx1 < layout.boxes[0].x && around.cx2 < layout.boxes[0].x)
        assertTrue("and still inside its part", around.at(0.5).first > layout.lanes[0].bounds.x)
    }

    fun `test an arrow back leaves on the left and arrives on the right`() {
        // A repository that enqueues a worker.
        val layout = layOut(listOf(UI, VIEW_MODEL, MIDDLE, UI), 0 to 1, 1 to 2, 2 to 3)
        val back = layout.routes[2]
        assertEquals(layout.boxes[2].x, back.first().x1)
        assertEquals(layout.boxes[3].right, back.last().x2)
        assertTrue("the head points left", back.last().cx2 > back.last().x2)
    }

    fun `test there and back are two arrows that don't meet`() {
        val layout = layOut(listOf(MIDDLE, MIDDLE), 0 to 1, 1 to 0)
        val (there, back) = layout.routes.map { it.single() }
        assertEquals("one begins where the other ends, but not at the same height", there.x1, back.x2)
        assertTrue(abs(there.y1 - back.y2) >= 5 && abs(there.y2 - back.y1) >= 5)
        assertTrue("both are level", there.y1 == there.y2 && back.y1 == back.y2)
    }

    fun `test it can be stopped`() {
        class Stopped : RuntimeException()
        val (sizes, links) = big(Random(5))
        var asked = 0
        try {
            layOutColumns(sizes, links) { if (++asked == 3) throw Stopped() }
            fail("it went on")
        } catch (_: Stopped) {
            assertEquals(3, asked)
        }
        try {
            val map = bigMap(20, 40)
            picture(map, Folds.of(map), AboutCode(), java.awt.Font(java.awt.Font.DIALOG, java.awt.Font.PLAIN, 12)) { throw Stopped() }
            fail("the picture went on")
        } catch (_: Stopped) {
        }
    }

    fun `test circles`() {
        val layout = layOut(listOf(MIDDLE, MIDDLE, MIDDLE, UI, UI), 0 to 1, 1 to 2, 2 to 0, 3 to 4, 4 to 3, 1 to 1)
        assertEquals(5, layout.boxes.size)
        for (a in 0 until 5) for (b in 0 until a) assertFalse("$a and $b", layout.boxes[a].overlaps(layout.boxes[b]))
        assertTrue("the one to itself isn't drawn", layout.routes[5].isEmpty())
        assertTrue(layout.routes.take(5).none { it.isEmpty() })
    }

    fun `test the same map always looks the same`() {
        val (sizes, links) = big(Random(7))
        val (first, second) = layOutColumns(sizes, links) to layOutColumns(sizes, links)
        assertEquals(first.boxes, second.boxes)
        assertEquals(first.routes, second.routes)
        assertEquals("whatever order the arrows come in", first.boxes, layOutColumns(sizes, links.shuffled(Random(3))).boxes)
    }

    fun `test arrows that can be drawn without crossing are`() {
        val turned = listOf(0 to 5, 1 to 4, 2 to 3)
        assertEquals(0, layOut(List(3) { UI } + List(3) { VIEW_MODEL }, *turned.toTypedArray()).crossings(turned))
        // Hidden trees, with the boxes in any order. Each needs a different order in every column.
        repeat(30) { seed ->
            val random = Random(seed)
            val names = (0 until 24).shuffled(random)
            val parts = arrayOfNulls<Part>(24)
            val links = ArrayList<Pair<Int, Int>>()
            for (n in 0 until 24) {
                parts[names[n]] = if (n < 3) UI else if (n < 9) VIEW_MODEL else END
                if (n >= 3) links += names[if (n < 9) (n - 3) / 2 else 3 + (n - 9) * 6 / 15] to names[n]
            }
            val layout = layOut(parts.map { it!! }, *links.toTypedArray())
            val between = links.groupBy { parts[it.first] }.values
            assertEquals("seed $seed", 0, between.sumOf { layout.crossings(it) })
        }
    }

    fun `test titles that are joined one to one are on one line`() {
        val boxes = layOutColumns(listOf(box(UI, 30.0), box(VIEW_MODEL, 200.0), box(MIDDLE, 90.0), box(END, 60.0)), listOf(LayoutLink(0, 1), LayoutLink(1, 2), LayoutLink(2, 3))).boxes
        assertEquals(1, boxes.map { Math.round(it.y) }.distinct().size)
    }

    fun `test an arrow is level or clearly isn't`() {
        // The worker of the bakery: two columns of middle boxes, and two ends that are too close to be level with everything.
        val parts = listOf(UI, MIDDLE, MIDDLE, MIDDLE, END, END)
        val links = listOf(0 to 1, 1 to 2, 2 to 3, 3 to 4, 1 to 5).map { LayoutLink(it.first, it.second) }
        for (source in 40..160 step 4) for (end in 40..120 step 4) {
            val heights = listOf(76.0, 56.0, source.toDouble(), 56.0, end.toDouble(), 76.0)
            val layout = layOutColumns(parts.zip(heights) { part, height -> box(part, height) }, links)
            for (curve in layout.routes.flatten()) assertFalse("$source and $end: $curve", abs(curve.y1 - curve.y2) in 0.1..7.0)
        }
    }

    fun `test most long lines have no bends`() {
        var bent = 0
        val long = (0 until 60).flatMap { seed ->
            val random = Random(seed)
            val boxes = List(18) { box(Part.entries[random.nextInt(4)], random.nextDouble(30.0, 140.0)) }
            val links = List(26) { LayoutLink(random.nextInt(18), random.nextInt(18)) }.distinct()
                .filter { boxes[it.from].part < boxes[it.to].part || boxes[it.from].part == MIDDLE && boxes[it.to].part == MIDDLE && it.from < it.to }
            layOutColumns(boxes, links).routes.filter { it.size > 3 }
        }
        for (route in long) if (route.drop(1).map { Math.round(it.y1 * 10) }.distinct().size > 1) bent++
        assertTrue("there are enough of them: ${long.size}", long.size > 100)
        // It is every second one if nothing straightens them. The rest have no room.
        assertTrue("$bent of ${long.size} are bent", bent < long.size / 4)
    }

    fun `test nothing at all, and a single box`() {
        assertTrue(layOutColumns(emptyList(), emptyList()).boxes.isEmpty())
        assertEquals(listOf(MIDDLE), layOut(listOf(MIDDLE)).lanes.map { it.part })
    }

    fun `test sixty boxes take no time worth mentioning`() {
        val (sizes, links) = big(Random(5))
        layOutColumns(sizes, links)
        val start = System.nanoTime()
        layOutColumns(sizes, links)
        val millis = (System.nanoTime() - start) / 1_000_000
        assertTrue("$millis ms", millis < 1500)
    }
}
