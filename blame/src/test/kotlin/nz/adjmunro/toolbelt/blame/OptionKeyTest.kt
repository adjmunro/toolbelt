package nz.adjmunro.toolbelt.blame

import com.intellij.ide.IdeEventQueue
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.testFramework.runInEdtAndWait
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.awt.AWTEvent
import java.awt.Component
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import java.awt.event.WindowEvent
import java.util.Collections
import javax.swing.JLabel
import javax.swing.JWindow

/** Sends key, mouse and window events through the IDE's event queue, as the window system would. */
class OptionKeyTest : GitBlameTestCase() {
    private lateinit var editor: Editor
    private lateinit var absolute: String
    private val recorder = CoroutineScope(Dispatchers.Unconfined)
    /** Every value, even one that lasted no time at all, because an unconfined collector runs inside the change. */
    private val held = Collections.synchronizedList(mutableListOf<Boolean>())
    private val relative = "Ada, 3 weeks ago · Add the file"

    override fun setUp() {
        super.setUp()
        write("a.txt", "one\ntwo\n")
        commit("Add the file", daysAgo = 21)
        openProject()
        editor = open("a.txt")
        waitForBlame(editor, relative)
        recorder.launch { service<OptionKey>().held.collect { held += it } }
        absolute = "Ada, ${BlameText.absolute((shownBlame() as LineBlame.Committed).date)} · Add the file"
    }

    override fun tearDown() {
        try {
            recorder.cancel()
            if (::editor.isInitialized) send(altUp())
        } finally {
            super.tearDown()
        }
    }

    fun `test holding Option shows the other date style until it is released`() {
        send(altDown())
        waitForBlame(editor, absolute)
        assertEquals(absolute, statusText())

        // Moving to another line keeps it.
        editor.moveTo(1)
        waitForBlame(editor, absolute)

        send(altUp())
        waitForBlame(editor, relative)
    }

    fun `test with absolute dates as the default, Option shows relative ones`() {
        BlameSettings.getInstance().change { it.copy(relativeDates = false) }
        waitForBlame(editor, absolute)
        send(altDown())
        waitForBlame(editor, relative)
        send(altUp())
        waitForBlame(editor, absolute)
    }

    fun `test a shortcut with Option never flashes the other style`() {
        // In one go, or a slow machine can take longer than the hold delay between the two keys.
        runInEdtAndWait {
            send(altDown())
            send(key(KeyEvent.KEY_PRESSED, KeyEvent.VK_LEFT, InputEvent.ALT_DOWN_MASK))
            send(key(KeyEvent.KEY_RELEASED, KeyEvent.VK_LEFT, InputEvent.ALT_DOWN_MASK))
        }
        assertStaysRelative()
        send(altUp())
        assertStaysRelative()
        assertEquals(listOf(false), held)
    }

    fun `test a shortcut after a long hold swaps back`() {
        send(altDown())
        waitForBlame(editor, absolute)
        send(key(KeyEvent.KEY_PRESSED, KeyEvent.VK_LEFT, InputEvent.ALT_DOWN_MASK))
        waitForBlame(editor, relative)
        // Some systems repeat the press of a key that is held.
        send(altDown())
        assertStaysRelative()
    }

    fun `test Option-click swaps back`() {
        send(altDown())
        waitForBlame(editor, absolute)
        send(mouse(MouseEvent.MOUSE_PRESSED, InputEvent.ALT_DOWN_MASK or InputEvent.BUTTON1_DOWN_MASK))
        waitForBlame(editor, relative)
        assertStaysRelative()
    }

    fun `test Option with another modifier does nothing`() {
        send(key(KeyEvent.KEY_PRESSED, KeyEvent.VK_ALT, InputEvent.ALT_DOWN_MASK or InputEvent.SHIFT_DOWN_MASK))
        assertStaysRelative()
    }

    fun `test losing the window swaps back`() {
        send(altDown())
        waitForBlame(editor, absolute)
        runInEdtAndWait {
            val window = JWindow()
            IdeEventQueue.getInstance().dispatchEvent(WindowEvent(window, WindowEvent.WINDOW_DEACTIVATED))
            window.dispose()
        }
        waitForBlame(editor, relative)
    }

    fun `test a release that never arrived is noticed on the next mouse move`() {
        send(altDown())
        waitForBlame(editor, absolute)
        send(mouse(MouseEvent.MOUSE_MOVED, 0))
        waitForBlame(editor, relative)
    }

    fun `test the key event is not consumed`() {
        val seen = mutableListOf<Int>()
        // Asked after ours. A dispatcher that consumes an event ends the round, so this would see nothing.
        val next = object : IdeEventQueue.NonLockedEventDispatcher {
            override fun dispatch(e: AWTEvent): Boolean {
                if (e is KeyEvent && !e.isConsumed) seen += e.id
                return false
            }
        }
        IdeEventQueue.getInstance().addDispatcher(next, testRootDisposable)

        send(altDown())
        waitForBlame(editor, absolute)
        send(altUp())

        assertEquals(listOf(KeyEvent.KEY_PRESSED, KeyEvent.KEY_RELEASED), seen)
    }

    /** Waits longer than the hold delay, after which a wrongly counted press would have shown. */
    private fun assertStaysRelative() {
        val before = held.size
        Thread.sleep(2 * OptionKey.HOLD_DELAY.inWholeMilliseconds)
        assertEquals(before, held.size)
        assertFalse(held.last())
        assertEquals(relative, statusText())
    }

    private fun send(event: (Component) -> AWTEvent) = runInEdtAndWait {
        IdeEventQueue.getInstance().dispatchEvent(event(JLabel()))
    }

    private fun altDown() = key(KeyEvent.KEY_PRESSED, KeyEvent.VK_ALT, InputEvent.ALT_DOWN_MASK)

    private fun altUp() = key(KeyEvent.KEY_RELEASED, KeyEvent.VK_ALT, 0)

    private fun key(id: Int, code: Int, modifiers: Int) = { source: Component ->
        KeyEvent(source, id, System.currentTimeMillis(), modifiers, code, KeyEvent.CHAR_UNDEFINED)
    }

    private fun mouse(id: Int, modifiers: Int) = { source: Component ->
        MouseEvent(source, id, System.currentTimeMillis(), modifiers, 1, 1, 1, false, if (id == MouseEvent.MOUSE_PRESSED) MouseEvent.BUTTON1 else 0)
    }
}
