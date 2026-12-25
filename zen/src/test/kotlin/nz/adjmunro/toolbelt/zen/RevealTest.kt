package nz.adjmunro.toolbelt.zen

import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.wm.ToolWindowAnchor.BOTTOM
import com.intellij.openapi.wm.ToolWindowAnchor.LEFT
import com.intellij.openapi.wm.ToolWindowAnchor.RIGHT

/** Bringing the tool windows back for a moment, and what happens to those that open in the meantime. */
class RevealTest : ZenTestCase() {
    fun `test double Esc shows the tool windows and their buttons, and hides them again`() {
        toolWindow("Project", LEFT)
        toolWindow("Terminal", BOTTOM)
        enter()

        doubleEscape()
        settle()
        assertEquals(setOf("Project", "Terminal"), visible())
        assertEquals(everythingHidden.copy(buttonStrips = true), bars)

        doubleEscape()
        settle()
        assertEmpty(visible())
        assertEquals(everythingHidden, bars)
    }

    fun `test quick presses lose nothing`() {
        toolWindow("Project", LEFT)
        toolWindow("Structure", LEFT, split = true)
        toolWindow("Terminal", BOTTOM)
        enter()

        repeat(7) { doubleEscape() }
        settle()
        assertEquals(setOf("Project", "Structure", "Terminal"), visible())
        repeat(4) {
            doubleEscape()
            settle()
        }
        assertEquals(setOf("Project", "Structure", "Terminal"), visible())
    }

    fun `test zen mode starts hidden, however it ended`() {
        toolWindow("Project", LEFT)
        enter()
        doubleEscape()
        settle()
        leave()

        enter()
        assertEmpty(visible())
        doubleEscape()
        settle()
        killAndRestart()
        assertEmpty(visible())
    }

    fun `test double Esc still toggles once in the second round of zen mode`() {
        toolWindow("Project", LEFT)
        enter()
        leave()
        enter()

        doubleEscape()
        settle()
        assertEquals(setOf("Project"), visible())
    }

    fun `test showing them leaves the focus alone`() {
        toolWindow("Project", LEFT)
        enter()
        doubleEscape()
        settle()
        assertFalse("the IDE's own sign that it gets the focus", manager.getLayout().getInfo("Project")!!.isActiveOnStart)
    }

    fun `test a bar that was off before stays off, whichever it is`() {
        settings.change { it.copy(revealBars = true) }
        val all = bars
        for (before in listOf(all.copy(toolbar = false), all.copy(navigationBar = false), all.copy(statusBar = false), all.copy(buttonStrips = false))) {
            setBars(before)
            enter()
            doubleEscape()
            settle()
            assertEquals(before, bars)
            leave()
        }
    }

    fun `test one that goes away for a while`() {
        val run = toolWindow("Run", BOTTOM)
        enter()
        run.isAvailable = false
        repeat(2) {
            doubleEscape()
            settle()
        }
        run.isAvailable = true
        settle()

        doubleEscape()
        settle()
        assertEquals(setOf("Run"), visible())
    }

    fun `test hiding one brings nothing back, even if the IDE is set to`() {
        Registry.get("ide.enable.toolwindow.stack").setValue(true, testRootDisposable)
        toolWindow("Project", LEFT)
        toolWindow("Commit", LEFT, visible = false).activate(null)
        assertEquals(setOf("Commit"), visible())

        enter()
        assertEmpty(visible())
    }

    fun `test the action shows and hides them too`() {
        toolWindow("Project", LEFT)
        settings.change { it.copy(doubleEscape = false) }
        enter()

        zen.toggleRevealed()
        settle()
        assertEquals(setOf("Project"), visible())
        zen.toggleRevealed()
        settle()
        assertEmpty(visible())
    }

    fun `test a tool window you open yourself shows, and stays when the rest comes back`() {
        toolWindow("Project", LEFT)
        toolWindow("Commit", LEFT, visible = false)
        toolWindow("Terminal", BOTTOM)
        enter()

        manager.getToolWindow("Commit")!!.activate(null)
        settle()
        assertEquals(setOf("Commit"), visible())

        // Project was in the same place.
        doubleEscape()
        settle()
        assertEquals(setOf("Commit", "Terminal"), visible())
        doubleEscape()
        settle()
        assertEmpty(visible())

        doubleEscape()
        settle()
        manager.getToolWindow("Commit")!!.hide()
        leave()
        assertEquals("Project comes back once its place is free", setOf("Project", "Terminal"), visible())
    }

    fun `test one that opens without the focus waits for double Esc`() {
        toolWindow("Project", LEFT)
        toolWindow("Run", BOTTOM, visible = false)
        toolWindow("Problems", RIGHT, visible = false)
        enter()

        manager.getToolWindow("Run")!!.activate(null, false)
        assertEmpty("hidden in the same event, so it is never painted", visible())
        manager.getToolWindow("Problems")!!.show()
        assertEmpty(visible())

        doubleEscape()
        settle()
        assertEquals(setOf("Problems", "Project", "Run"), visible())
    }

    fun `test one that opens first and takes the focus next shows`() {
        toolWindow("Find", BOTTOM, visible = false)
        enter()

        val find = manager.getToolWindow("Find")!!
        find.show()
        find.activate(null)
        settle()

        assertEquals(setOf("Find"), visible())
    }

    fun `test one that takes the place of a tool window in use stays`() {
        toolWindow("Terminal", BOTTOM, visible = false)
        toolWindow("Run", BOTTOM, visible = false)
        enter()
        manager.getToolWindow("Terminal")!!.activate(null)

        manager.getToolWindow("Run")!!.activate(null, false)
        settle()

        assertEquals("or the place would be left empty", setOf("Run"), visible())
    }

    fun `test a tool window you close while they are showing stays closed`() {
        toolWindow("Project", LEFT)
        toolWindow("Terminal", BOTTOM)
        enter()
        doubleEscape()
        settle()

        manager.getToolWindow("Terminal")!!.hide()
        doubleEscape()
        settle()
        doubleEscape()
        settle()

        assertEquals(setOf("Project"), visible())
    }

    fun `test a new arrangement picked in zen mode is the one that comes back`() {
        toolWindow("Project", LEFT)
        toolWindow("Terminal", BOTTOM)
        val withTerminalOnly = manager.getLayout().copy().also { it.getInfo("Project")!!.isVisible = false }
        enter()

        manager.setLayout(withTerminalOnly)
        settle()
        assertEmpty(visible())

        doubleEscape()
        settle()
        assertEquals(setOf("Terminal"), visible())
    }
}
