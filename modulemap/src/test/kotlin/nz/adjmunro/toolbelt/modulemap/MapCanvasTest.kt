package nz.adjmunro.toolbelt.modulemap

import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.util.ref.GCWatcher
import com.intellij.util.ui.UIUtil
import nz.adjmunro.toolbelt.canvas.MapColors
import nz.adjmunro.toolbelt.canvas.MapView
import java.awt.Dimension
import java.awt.Point
import java.awt.Rectangle
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage
import kotlin.math.roundToInt
import kotlin.random.Random

/** What is painted, and which part of the map that is. */
class MapCanvasTest : BasePlatformTestCase() {
    private fun module(path: String, isOptional: Boolean = false, label: String = path) =
        MapModule(path, label, path, path.trim(':').substringBefore(':'), null, "", isOptional)

    private fun drawing(map: ModuleMap, withTests: Boolean = true) = draw(map, MapOptions(withTests, null, UIUtil.getLabelFont()))

    /** [count] modules with about [each] arrows from each of them. */
    private fun many(count: Int, each: Int): ModuleMap {
        val random = Random(1)
        val arrows = (0 until count).flatMap { from -> List(each) { random.nextInt(count) }.filter { it > from }.distinct().map { MapArrow(from, it, isForTests = false, isDeclared = true) } }
        return ModuleMap(List(count) { module(":g${it % 20}:module-$it") }, arrows)
    }

    private fun canvas(map: ModuleMap) = MapCanvas().apply {
        size = Dimension(1200, 400)
        show(drawing(map))
    }

    private fun MapCanvas.picture(): BufferedImage = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB).also {
        val g = it.createGraphics()
        paint(g)
        g.dispose()
    }

    private fun MapCanvas.middleOf(index: Int) = view.toScreen(drawing.modules[index].box).let { Point(it.centerX.roundToInt(), it.centerY.roundToInt()) }

    /** How far it is from the start of one dash to that of the next, in the line of a single arrow. None if it has no gaps. */
    private fun dash(isForTests: Boolean, isDeclared: Boolean): Double? {
        // The last one is only here to make room between the others.
        val modules = listOf(module(":a"), module(":b"), module(":one-with-a-rather-long-name"))
        val canvas = canvas(ModuleMap(modules, listOf(MapArrow(0, 1, isForTests, isDeclared))))
        val (from, to) = canvas.drawing.modules.map { canvas.view.toScreen(it.box) }
        val picture = canvas.picture()
        // Beside the head of the arrow, which reaches back from the edge of the box.
        val isEmpty = (from.right.toInt() + 2..to.x.toInt() - 12).map { picture.getRGB(it, from.centerY.roundToInt()) == MapColors.background.rgb }
        val starts = isEmpty.zipWithNext().count { (before, after) -> before && !after }
        return if (starts == 0) null else isEmpty.size.toDouble() / starts
    }

    fun `test what a script declares has a plain line, what only the sync knows a dashed one, and tests a dotted one`() {
        assertNull(dash(isForTests = false, isDeclared = true))
        val dashed = dash(isForTests = false, isDeclared = false)!!
        val dotted = dash(isForTests = true, isDeclared = true)!!
        assertTrue("dots are closer together than dashes: $dotted and $dashed", dotted * 1.5 < dashed)
        assertEquals("that it is for tests says more than who knows about it", dotted, dash(isForTests = true, isDeclared = false))
    }

    fun `test switching tests on moves nothing, whatever it brings in`() {
        val map = ModuleMap(
            listOf(module(":", true, "a-root-project-with-quite-a-long-name"), module(":app"), module(":core"), module(":x"), module(":y"), module(":z")),
            listOf(MapArrow(1, 2, isForTests = false, isDeclared = true), MapArrow(0, 1, isForTests = true, isDeclared = true)),
        )
        fun boxes(withTests: Boolean) = drawing(map, withTests).modules.associate { it.module.key to it.box }
        assertEquals(boxes(false), boxes(true) - ":")
        assertEquals(6, boxes(true).size)
    }

    fun `test the zoom and the place survive a map that is empty for a moment`() {
        val map = many(40, 2)
        val canvas = canvas(map)
        canvas.zoom(4.0, Point(300, 200))
        val view = canvas.view
        canvas.show(drawing(ModuleMap(emptyList(), emptyList())))
        canvas.show(drawing(map))
        assertEquals(view, canvas.view)

        // Another branch, with more modules.
        val middle = map.modules.indices.minBy { canvas.middleOf(it).distance(600.0, 200.0) }
        val at = canvas.middleOf(middle)
        canvas.select(middle)
        canvas.show(drawing(ModuleMap(emptyList(), emptyList())))
        canvas.show(drawing(many(70, 2)))
        assertTrue("from $at to ${canvas.middleOf(middle)}", canvas.middleOf(middle).distance(at) <= 1.0)
    }

    fun `test the zoom and the place survive being squeezed to nothing`() {
        val canvas = canvas(many(40, 2))
        canvas.zoom(0.5, Point(300, 200))
        val view = canvas.view
        canvas.setBounds(0, 0, 1200, 0)
        canvas.setBounds(0, 0, 1200, 400)
        assertEquals(view, canvas.view)
    }

    fun `test a map that was fitted in still is, however much smaller or bigger it gets`() {
        val canvas = canvas(many(400, 5))
        fun margins() = canvas.view.toScreen(canvas.drawing.bounds!!).let { listOf(it.x, it.y, 1200 - it.right, canvas.height - it.bottom) }
        canvas.show(drawing(many(8, 2)))
        assertTrue("readable at ${canvas.view.scale}", canvas.view.scale > 0.5)
        canvas.show(drawing(many(60, 3)))
        assertTrue("${margins()}", margins().all { it >= 0 })
        canvas.setBounds(0, 0, 1200, 200)
        assertTrue("after a resize ${margins()}", margins().all { it >= 0 })
    }

    fun `test zooming out never zooms in, though the window has grown around a map that was further out`() {
        val canvas = canvas(many(400, 5))
        canvas.setBounds(0, 0, 200, 100)
        canvas.zoom(1.01, Point(100, 50))
        val small = canvas.view.scale
        assertTrue("$small", small < MapView.SMALLEST)
        canvas.setBounds(0, 0, 4000, 3000)
        canvas.zoom(0.9, Point(100, 50))
        assertEquals(small, canvas.view.scale)
        canvas.zoom(1.1, Point(100, 50))
        assertEquals("and in is only as far as asked", small * 1.1, canvas.view.scale, 0.0001)
    }

    fun `test a map with a great many lines gets smooth ones once it is still`() {
        val canvas = canvas(many(300, 8))
        val smooth = BufferedImage(canvas.width, canvas.height, BufferedImage.TYPE_INT_RGB)
        val g = smooth.createGraphics()
        g.color = MapColors.background
        g.fillRect(0, 0, canvas.width, canvas.height)
        MapPainter(g, Rectangle(canvas.size), canvas.drawing, canvas.view).paintAll(isFaded = false, isQuick = false)
        g.dispose()
        assertFalse("there is no time for that at first", same(smooth, canvas.picture()))
        PlatformTestUtil.waitWithEventsDispatching("still rough", { same(smooth, canvas.picture()) }, 10)
    }

    fun `test a big map is forgotten once there is a small one`() {
        val canvas = canvas(many(300, 8))
        val watcher = GCWatcher.tracking(canvas.drawing.modules.first().module)
        val rough = canvas.picture()
        PlatformTestUtil.waitWithEventsDispatching("no smooth picture", { !same(rough, canvas.picture()) }, 10)
        canvas.show(drawing(many(5, 1)))
        canvas.picture()
        watcher.ensureCollected()
    }

    private fun same(a: BufferedImage, b: BufferedImage) = a.getRGB(0, 0, a.width, a.height, null, 0, a.width).contentEquals(b.getRGB(0, 0, b.width, b.height, null, 0, b.width))

    fun `test nothing stands out when the window comes back`() {
        val canvas = canvas(many(10, 1))
        val before = canvas.picture()
        val at = canvas.middleOf(0)
        canvas.dispatchEvent(MouseEvent(canvas, MouseEvent.MOUSE_MOVED, 0, 0, at.x, at.y, 0, false))
        assertFalse(same(before, canvas.picture()))
        canvas.removeNotify()
        assertTrue(same(before, canvas.picture()))
    }
}
