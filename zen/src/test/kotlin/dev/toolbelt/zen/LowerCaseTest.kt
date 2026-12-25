package dev.toolbelt.zen

import java.awt.event.InputEvent
import java.awt.event.KeyEvent

/** Every component gets the same event object, so its character after dispatch is what a terminal or search box types. */
class LowerCaseTest : ZenTestCase() {
    fun `test letters are lower case while caps lock shows the tool windows`() {
        enter()
        pressCapsLock()

        assertEquals("a", typed('A'))
        assertEquals("é", typed('É'))
        assertEquals("1", typed('1'))
        assertEquals("a", typed('a'))
    }

    fun `test all three events of a key press agree`() {
        enter()
        pressCapsLock()

        assertEquals('a', key(KeyEvent.KEY_PRESSED, KeyEvent.VK_A, 'A').keyChar)
        assertEquals('a', key(KeyEvent.KEY_RELEASED, KeyEvent.VK_A, 'A').keyChar)
    }

    fun `test shift still gives capitals`() {
        enter()
        pressCapsLock()

        assertEquals("A", typed('A', InputEvent.SHIFT_DOWN_MASK))
    }

    fun `test letters made with option are lower case, but its symbols are left alone`() {
        enter()
        pressCapsLock()

        assertEquals("ø", typed('Ø', InputEvent.ALT_DOWN_MASK))
        assertEquals("Ω", typed('Ω', InputEvent.ALT_DOWN_MASK))
    }

    fun `test shortcuts are left alone`() {
        enter()
        pressCapsLock()

        assertEquals("A", typed('A', InputEvent.META_DOWN_MASK))
    }

    fun `test a capital that isn't caps lock's doing stays`() {
        enter()

        assertEquals("A", typed('A'))
    }

    fun `test it only happens in zen mode, with caps lock as the reveal key and the setting on`() {
        capsLock = true
        assertEquals("A", typed('A'))

        enter()
        assertEquals("a", typed('A'))
        settings.change { it.copy(keepLowerCase = false) }
        assertEquals("A", typed('A'))
        settings.change { it.copy(keepLowerCase = true, revealKey = RevealKey.NONE) }
        assertEquals("A", typed('A'))
        settings.change { it.copy(revealKey = RevealKey.CAPS_LOCK) }
        assertEquals("a", typed('A'))

        leave()
        assertEquals("A", typed('A'))
    }

    private fun typed(char: Char, modifiers: Int = 0): String =
        key(KeyEvent.KEY_TYPED, KeyEvent.VK_UNDEFINED, char, modifiers).keyChar.toString()
}
