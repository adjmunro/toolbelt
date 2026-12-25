package dev.toolbelt.palette

import junit.framework.TestCase
import java.awt.Point
import java.awt.Rectangle

/** A palette at 1000,100 of 600 by 440 with a strip of 40 and two tool windows side by side, and the main window at 0,0. */
class LandingTest : TestCase() {
    private val window = Site.Window.OfPalette(1)
    private val left = Rectangle(1000, 140, 300, 400)
    private val right = Rectangle(1300, 140, 300, 400)
    private val palette = Site(
        window, Rectangle(1000, 100, 600, 440), Rectangle(1000, 100, 600, 40),
        listOf(Rectangle(1080, 104, 100, 32), Rectangle(1184, 104, 100, 32)), Rectangle(1000, 140, 600, 400), mapOf("a" to left, "b" to right),
    )
    private val main = Site(Site.Window.Main, Rectangle(0, 0, 900, 800))
    private val sites = listOf(palette, main)

    fun `test the nearest quarter of a tool window is an edge and its middle a tab`() {
        assertEquals(Spot.Beside(Side.LEFT, "b") to Rectangle(1300, 140, 150, 400), at(1370, 340))
        assertEquals(Spot.Beside(Side.RIGHT, "b") to Rectangle(1450, 140, 150, 400), at(1530, 340))
        assertEquals(Spot.Beside(Side.TOP, "a") to Rectangle(1000, 140, 300, 200), at(1150, 230))
        assertEquals(Spot.Beside(Side.BOTTOM, "a") to Rectangle(1000, 340, 300, 200), at(1150, 450))
        assertEquals("in a corner the nearer edge counts", Spot.Beside(Side.TOP, "a"), at(1060, 160).first)
        assertEquals(Spot.InStrip(2) to palette.content, at(1150, 340))
        assertEquals("a quarter is the limit", Spot.InStrip(2), at(1376, 340).first)
    }

    fun `test the strip takes a tab at that place`() {
        assertEquals(0, (at(1010, 120).first as Spot.InStrip).index)
        assertEquals(1, (at(1140, 120).first as Spot.InStrip).index)
        val (spot, area) = at(1500, 120)
        assertEquals(Spot.InStrip(2), spot)
        assertEquals("after the last tab", 1284, area.x)
        assertEquals("an empty palette", Spot.InStrip(0), (land(Point(20, 60), listOf(Site(window, Rectangle(0, 0, 90, 90), Rectangle(0, 0, 90, 40)))) as Outcome.Lands).landing.spot)
    }

    fun `test a tool window over itself stays`() {
        assertEquals(Outcome.Stays, land(Point(1010, 340), sites, source = Source(window, "a")))
        assertEquals(Outcome.Stays, land(Point(1150, 340), sites, source = Source(window, "a")))
        assertEquals(Spot.Beside(Side.LEFT, "b"), (land(Point(1310, 340), sites, source = Source(window, "a")) as Outcome.Lands).landing.spot)
    }

    fun `test the front tab over its own content stays, and over the strip moves`() {
        assertEquals(Outcome.Stays, land(Point(1310, 340), sites, source = Source(window, null)))
        assertEquals(Spot.InStrip(0), (land(Point(1010, 120), sites, source = Source(window, null)) as Outcome.Lands).landing.spot)
        val other = Source(Site.Window.OfPalette(2), null)
        assertEquals("the content of another palette is fine", Spot.Beside(Side.LEFT, "b"), (land(Point(1310, 340), sites, source = other) as Outcome.Lands).landing.spot)
    }

    fun `test the main window has a dock on three sides, and sends the rest home`() {
        assertEquals(Spot.Dock(Side.LEFT, false) to Rectangle(0, 0, 225, 400), at(50, 200))
        assertEquals(Spot.Dock(Side.LEFT, true), at(50, 500).first)
        assertEquals(Spot.Dock(Side.RIGHT, false), at(880, 200).first)
        assertEquals(Spot.Dock(Side.BOTTOM, false), at(300, 780).first)
        assertEquals(Spot.Dock(Side.BOTTOM, true) to Rectangle(450, 600, 450, 200), at(600, 780))
        assertEquals(Spot.Dock(null, false), at(450, 100).first)
    }

    fun `test a whole window can lie on top of the main one`() {
        assertEquals(Outcome.Free, land(Point(450, 300), sites, moving = Rectangle(400, 290, 300, 200)))
        assertEquals(Outcome.Free, land(Point(2000, 2000), sites))
    }

    fun `test the topmost window counts`() {
        val above = Site(Site.Window.OfToolWindow("x"), Rectangle(1200, 100, 300, 300), cells = mapOf("x" to Rectangle(1200, 130, 300, 270)))
        assertEquals(Site.Window.OfToolWindow("x"), (land(Point(1350, 260), listOf(above, palette)) as Outcome.Lands).landing.window)
        assertEquals(window, (land(Point(1350, 260), listOf(palette, above)) as Outcome.Lands).landing.window)
    }

    fun `test edge against edge joins into a window as large as both`() {
        assertEquals(Triple(Side.RIGHT, Rectangle(1000, 100, 900, 440), 1 / 3f), against(Rectangle(1608, 150, 300, 400)))
        assertEquals(Triple(Side.LEFT, Rectangle(700, 100, 900, 440), 1 / 3f), against(Rectangle(690, 100, 300, 400)))
        assertEquals(Triple(Side.BOTTOM, Rectangle(1000, 100, 600, 660), 1 / 3f), against(Rectangle(1100, 535, 500, 220)))
        assertEquals(Side.TOP, against(Rectangle(1000, -112, 500, 200))?.first)
    }

    fun `test windows that are too far apart or hardly next to each other don't join`() {
        assertNull(against(Rectangle(1613, 150, 300, 400)))
        assertNull(against(Rectangle(1600, 400, 300, 400)))
        assertNotNull(against(Rectangle(1600, 330, 300, 400)))
        assertNull("the main window doesn't take whole windows", against(Rectangle(900, 100, 60, 400)))
    }

    private fun against(moving: Rectangle): Triple<Side, Rectangle, Float>? {
        val outcome = land(Point(moving.x + 20, moving.y + 10), sites, moving)
        val landing = (outcome as? Outcome.Lands)?.landing ?: return null
        val spot = landing.spot as Spot.Beside
        assertNull(spot.toolWindow)
        return Triple(spot.side, landing.joined!!, spot.share)
    }

    private fun at(x: Int, y: Int): Pair<Spot, Rectangle> = (land(Point(x, y), sites) as Outcome.Lands).landing.let { it.spot to it.area }
}
