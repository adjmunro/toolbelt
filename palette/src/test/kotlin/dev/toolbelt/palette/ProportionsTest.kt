package dev.toolbelt.panel

import com.intellij.openapi.ui.Splitter
import com.intellij.openapi.ui.ThreeComponentsSplitter
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import javax.swing.JPanel

/** With the IDE's splitters, nested the way it nests them, in a window of 1000 by 800. */
class ProportionsTest : BasePlatformTestCase() {
    private val centre = PanelCentre()
    private val across = ThreeComponentsSplitter(false)
    private val down = ThreeComponentsSplitter(true)
    private val outer get() = if (down.parent == null) down else across
    private val proportions = Proportions(centre)
    private val left = JPanel()
    private val right = JPanel()
    private val bottom = JPanel()

    override fun setUp() {
        super.setUp()
        for (splitter in listOf(across, down)) {
            splitter.dividerWidth = 0
            splitter.minSize = 30
        }
        across.innerComponent = centre
        down.innerComponent = across
        size(1000, 800)
    }

    fun `test the tool windows share the whole window`() {
        across.firstComponent = left
        across.lastComponent = right
        down.lastComponent = bottom

        proportions.set(Shares(left = 0.3f, right = 0.7f, bottom = 0.25f))
        layout()

        assertEquals(listOf(300, 700, 200), listOf(left.width, right.width, bottom.height))
        assertEquals("nothing is left in the middle", 0, centre.width)
        assertEquals(600, left.height)
    }

    fun `test one tool window fills the window on any side`() {
        for ((component, place) in listOf(left to across::firstComponent, right to across::lastComponent, bottom to down::lastComponent)) {
            place.set(component)
            proportions.set(Shares(left = 0.2f, right = 0.2f, bottom = 0.2f))
            layout()
            assertEquals(1000 to 800, component.width to component.height)
            place.set(null)
        }
        layout()
        assertEquals("an empty tab shows its text", 1000 to 800, centre.width to centre.height)
    }

    fun `test the divider can be dragged either way`() {
        across.firstComponent = left
        across.lastComponent = right
        proportions.set(Shares())
        layout()

        // The IDE lets it go as far as the size it has for the other side.
        assertTrue(across.getMaxSize(true) > 900)
        across.firstSize = 800
        layout()

        assertEquals(Shares(left = 0.8f, right = 0.2f), proportions.read(Shares()))
    }

    fun `test dragging the bottom is told apart from a new window size`() {
        across.firstComponent = left
        down.lastComponent = bottom
        proportions.set(Shares())
        layout()
        val shape = proportions.shape()

        down.lastSize = 200
        layout()
        assertEquals(shape, proportions.shape())
        val shares = proportions.read(Shares())
        assertEquals(Shares(bottom = 0.25f), shares)

        size(500, 400)
        assertFalse(shape == proportions.shape())
        proportions.set(shares)
        layout()
        assertEquals(100, bottom.height)

        val smaller = proportions.shape()
        across.firstComponent = right
        assertFalse("another tool window in the same place", smaller == proportions.shape())
    }

    fun `test two on one side keep their proportion`() {
        val both = Splitter(true, 0.5f).apply {
            firstComponent = JPanel()
            secondComponent = JPanel()
        }
        across.firstComponent = both
        proportions.set(Shares(leftSplit = 0.3f))
        assertEquals(0.3f, both.proportion)

        both.proportion = 0.6f
        assertEquals(Shares(leftSplit = 0.6f), proportions.read(Shares(leftSplit = 0.3f)))
    }

    fun `test the wide screen layout has three next to each other`() {
        across.innerComponent = null
        down.innerComponent = null
        down.innerComponent = centre
        across.innerComponent = down
        size(1000, 800)
        across.firstComponent = left
        across.lastComponent = right
        down.lastComponent = bottom

        proportions.set(Shares(left = 0.2f, right = 0.3f))
        layout()

        assertEquals(listOf(200, 500, 300), listOf(left.width, bottom.width, right.width))
        assertEquals(800, bottom.height)
        across.lastSize = 400
        layout()
        assertEquals(Shares(left = 0.2f, right = 0.4f), proportions.read(Shares(left = 0.2f, right = 0.3f)))
    }

    fun `test a share that makes no sense leaves something to see`() {
        across.firstComponent = left
        across.lastComponent = right
        for (share in listOf(0f, -3f, Float.NaN, 7f)) {
            proportions.set(Shares(left = share, right = 0.5f))
            layout()
            assertTrue("$share", left.width >= 30 && right.width >= 30)
        }
    }

    private fun size(width: Int, height: Int) {
        outer.setBounds(0, 0, width, height)
        layout()
    }

    private fun layout() {
        val inner = outer.innerComponent as ThreeComponentsSplitter
        outer.doLayout()
        inner.doLayout()
    }
}
