package dev.toolbelt.zen

import com.intellij.openapi.wm.ToolWindowAnchor.BOTTOM
import com.intellij.openapi.wm.ToolWindowAnchor.LEFT
import com.intellij.openapi.wm.ToolWindowAnchor.RIGHT
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import javax.swing.JPanel

/** Bringing the tool windows back for a moment, and what happens to those that open in the meantime. */
class RevealTest : ZenTestCase() {
    fun `test caps lock shows the tool windows and their buttons, and hides them again`() {
        toolWindow("Project", LEFT)
        toolWindow("Terminal", BOTTOM)
        enter()

        pressCapsLock()
        settle()
        assertEquals(setOf("Project", "Terminal"), visible())
        assertEquals(everythingHidden.copy(buttonStrips = true), bars)

        pressCapsLock()
        settle()
        assertEmpty(visible())
        assertEquals(everythingHidden, bars)
    }

    fun `test quick presses lose nothing`() {
        toolWindow("Project", LEFT)
        toolWindow("Structure", LEFT, split = true)
        toolWindow("Terminal", BOTTOM)
        enter()

        repeat(7) { pressCapsLock() }
        settle()
        assertEquals(setOf("Project", "Structure", "Terminal"), visible())
        repeat(4) {
            pressCapsLock()
            settle()
        }
        assertEquals(setOf("Project", "Structure", "Terminal"), visible())
    }

    fun `test caps lock that is already on when zen mode starts shows them from the start`() {
        toolWindow("Project", LEFT)
        capsLock = true

        enter()
        assertEquals(setOf("Project"), visible())
        assertFalse("the rest is hidden", bars.toolbar)

        pressCapsLock()
        settle()
        assertEmpty(visible())
    }

    fun `test caps lock pressed in another app counts once you are back`() {
        toolWindow("Project", LEFT)
        enter()

        capsLock = true
        switchToTheIde()
        settle()
        assertEquals(setOf("Project"), visible())

        capsLock = false
        switchToTheIde()
        settle()
        assertEmpty(visible())
    }

    fun `test the action shows them whatever caps lock says, until caps lock changes`() {
        toolWindow("Project", LEFT)
        enter()

        zen.toggleRevealed()
        settle()
        assertEquals(setOf("Project"), visible())
        switchToTheIde()
        settle()
        assertEquals("coming back to the window is no reason to hide them", setOf("Project"), visible())

        zen.toggleRevealed()
        settle()
        assertEmpty(visible())
    }

    fun `test caps lock does nothing outside zen mode, or when it isn't the reveal key`() {
        toolWindow("Project", LEFT)
        pressCapsLock()
        pressCapsLock()
        settle()
        assertEquals(setOf("Project"), visible())

        settings.change { it.copy(revealKey = RevealKey.NONE) }
        enter()
        pressCapsLock()
        switchToTheIde()
        settle()
        assertEmpty(visible())
    }

    fun `test choosing caps lock while its light is on shows them at once`() {
        toolWindow("Project", LEFT)
        settings.change { it.copy(revealKey = RevealKey.NONE) }
        enter()
        capsLock = true

        settings.change { it.copy(revealKey = RevealKey.CAPS_LOCK) }
        assertEquals(setOf("Project"), visible())

        settings.change { it.copy(revealKey = RevealKey.NONE) }
        assertEmpty(visible())
    }

    fun `test double Esc shows and hides them`() {
        toolWindow("Project", LEFT)
        settings.change { it.copy(revealKey = RevealKey.DOUBLE_ESCAPE) }
        enter()

        escape(at = 1000)
        settle()
        assertEmpty(visible())
        escape(at = 1150)
        settle()
        assertEquals(setOf("Project"), visible())

        escape(at = 5000)
        escape(at = 5150)
        settle()
        assertEmpty(visible())
    }

    fun `test Esc is left for the IDE`() {
        settings.change { it.copy(revealKey = RevealKey.DOUBLE_ESCAPE) }
        enter()

        escape(at = 1000)
        val second = key(KeyEvent.KEY_PRESSED, KeyEvent.VK_ESCAPE, '\u001b', at = 1150)

        assertTrue(zen.isRevealed)
        assertFalse(second.isConsumed)
    }

    fun `test what isn't a double Esc`() {
        toolWindow("Project", LEFT)
        settings.change { it.copy(revealKey = RevealKey.DOUBLE_ESCAPE) }
        enter()

        // Too slow.
        escape(at = 1000)
        escape(at = 2000)
        settle()
        assertEmpty(visible())

        // Another key in between.
        escape(at = 11_000)
        key(KeyEvent.KEY_PRESSED, KeyEvent.VK_A, 'a', at = 11_080)
        key(KeyEvent.KEY_RELEASED, KeyEvent.VK_A, 'a', at = 11_090)
        escape(at = 11_150)
        settle()
        assertEmpty(visible())

        // A click in between.
        escape(at = 21_000)
        send(MouseEvent(JPanel(), MouseEvent.MOUSE_PRESSED, 21_080, InputEvent.BUTTON1_DOWN_MASK, 1, 1, 1, false, MouseEvent.BUTTON1))
        escape(at = 21_150)
        settle()
        assertEmpty(visible())

        // Holding it down.
        for (at in 31_000L..31_500L step 50) key(KeyEvent.KEY_PRESSED, KeyEvent.VK_ESCAPE, '\u001b', at = at)
        key(KeyEvent.KEY_RELEASED, KeyEvent.VK_ESCAPE, '\u001b', at = 31_550)
        settle()
        assertEmpty(visible())

        // ⇧Esc is the IDE's shortcut for hiding a tool window.
        repeat(2) {
            key(KeyEvent.KEY_PRESSED, KeyEvent.VK_ESCAPE, '\u001b', InputEvent.SHIFT_DOWN_MASK, at = 41_000L + it * 100)
            key(KeyEvent.KEY_RELEASED, KeyEvent.VK_ESCAPE, '\u001b', InputEvent.SHIFT_DOWN_MASK, at = 41_050L + it * 100)
        }
        settle()
        assertEmpty(visible())
    }

    fun `test an Esc that closes the completion list doesn't count`() {
        toolWindow("Project", LEFT)
        settings.change { it.copy(revealKey = RevealKey.DOUBLE_ESCAPE) }
        myFixture.configureByText("a.txt", "completion compliment com<caret>")
        myFixture.completeBasic()
        assertNotNull(myFixture.lookup)
        enter()

        escape(at = 1000)
        com.intellij.codeInsight.lookup.LookupManager.getInstance(project).hideActiveLookup()
        escape(at = 1150)
        settle()
        assertEmpty(visible())
        escape(at = 1300)
        settle()
        assertEquals("the two after it do", setOf("Project"), visible())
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
        pressCapsLock()
        settle()
        assertEquals(setOf("Commit", "Terminal"), visible())
        pressCapsLock()
        settle()
        assertEmpty(visible())

        pressCapsLock()
        settle()
        manager.getToolWindow("Commit")!!.hide()
        leave()
        assertEquals("Project comes back once its place is free", setOf("Project", "Terminal"), visible())
    }

    fun `test one that opens without the focus waits for the reveal key`() {
        toolWindow("Project", LEFT)
        toolWindow("Run", BOTTOM, visible = false)
        toolWindow("Problems", RIGHT, visible = false)
        enter()

        manager.getToolWindow("Run")!!.activate(null, false)
        assertEmpty("hidden in the same event, so it is never painted", visible())
        manager.getToolWindow("Problems")!!.show()
        assertEmpty(visible())

        pressCapsLock()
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
        pressCapsLock()
        settle()

        manager.getToolWindow("Terminal")!!.hide()
        pressCapsLock()
        settle()
        pressCapsLock()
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

        pressCapsLock()
        settle()
        assertEquals(setOf("Terminal"), visible())
    }

    private fun escape(at: Long) {
        key(KeyEvent.KEY_PRESSED, KeyEvent.VK_ESCAPE, '\u001b', at = at)
        key(KeyEvent.KEY_TYPED, KeyEvent.VK_UNDEFINED, '\u001b', at = at)
        key(KeyEvent.KEY_RELEASED, KeyEvent.VK_ESCAPE, '\u001b', at = at + 50)
    }
}
