package dev.toolbelt.zen

import com.intellij.codeInsight.lookup.LookupManager
import com.intellij.find.EditorSearchSession
import com.intellij.ide.IdeEventQueue
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.ToolWindowAnchor.BOTTOM
import java.awt.AWTEvent
import java.awt.Component
import java.awt.DefaultKeyboardFocusManager
import java.awt.KeyboardFocusManager
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import javax.swing.JPanel

/** Which presses of Esc count. The IDE's own handling of Esc runs for real, in an editor that thinks it has the focus. */
class DoubleEscapeTest : ZenTestCase() {
    private lateinit var editor: Editor

    /** Nothing here is on screen, so nothing can have the real focus. */
    private var focusOwner: Component? = null

    override fun setUp() {
        super.setUp()
        myFixture.configureByText("a.txt", "completion compliment com<caret>")
        editor = myFixture.editor
        focusOwner = editor.contentComponent
        val real = KeyboardFocusManager.getCurrentKeyboardFocusManager()
        KeyboardFocusManager.setCurrentKeyboardFocusManager(object : DefaultKeyboardFocusManager() {
            override fun getFocusOwner(): Component? = this@DoubleEscapeTest.focusOwner
        })
        Disposer.register(testRootDisposable) { KeyboardFocusManager.setCurrentKeyboardFocusManager(real) }
        enter()
    }

    fun `test twice in the editor counts, once doesn't, and neither is taken from the IDE`() {
        assertFalse(escape().isConsumed)
        assertFalse(zen.isRevealed)

        assertFalse(escape().isConsumed)
        assertTrue(zen.isRevealed)

        escape()
        assertTrue("a third is the first of the next pair", zen.isRevealed)
        escape()
        assertFalse(zen.isRevealed)
    }

    fun `test two slow ones don't count`() {
        escape()
        pause()
        escape()
        assertFalse(zen.isRevealed)
    }

    fun `test another key or a click in between`() {
        escape()
        key(KeyEvent.KEY_PRESSED, KeyEvent.VK_A, 'a')
        key(KeyEvent.KEY_RELEASED, KeyEvent.VK_A, 'a')
        escape()
        assertFalse(zen.isRevealed)

        pause()
        escape()
        send(MouseEvent(JPanel(), MouseEvent.MOUSE_PRESSED, 0, InputEvent.BUTTON1_DOWN_MASK, 1, 1, 1, false, MouseEvent.BUTTON1))
        escape()
        assertFalse(zen.isRevealed)
    }

    fun `test holding the key down`() {
        repeat(9) {
            key(KeyEvent.KEY_PRESSED, KeyEvent.VK_ESCAPE, ESC)
            assertFalse(zen.isRevealed)
        }
    }

    fun `test shift Esc is another shortcut`() {
        escape(InputEvent.SHIFT_DOWN_MASK)
        escape(InputEvent.SHIFT_DOWN_MASK)
        assertFalse(zen.isRevealed)
    }

    fun `test one that clears the selection`() {
        editor.selectionModel.setSelection(0, 5)

        escape()
        assertFalse("Esc still does its job", editor.selectionModel.hasSelection())
        escape()
        assertFalse(zen.isRevealed)
        escape()
        assertTrue("the two after it count", zen.isRevealed)
    }

    fun `test one that goes back to a single caret`() {
        editor.caretModel.addCaret(editor.offsetToVisualPosition(0), false)

        escape()
        assertEquals("Esc still does its job", 1, editor.caretModel.caretCount)
        escape()
        assertFalse(zen.isRevealed)
        escape()
        assertTrue("the two after it count", zen.isRevealed)
    }

    fun `test one while the completion list is open`() {
        myFixture.completeBasic()
        assertNotNull(myFixture.lookup)

        escape()
        // The list isn't on screen here, so Esc doesn't reach it.
        LookupManager.getInstance(project).hideActiveLookup()
        escape()
        assertFalse(zen.isRevealed)
        escape()
        assertTrue("the two after it count", zen.isRevealed)
    }

    fun `test one that only hides a hint such as the light bulb counts`() {
        IdeEventQueue.getInstance().addDispatcher(consumeEscape { }, testRootDisposable)

        escape()
        assertTrue(escape().isConsumed)

        assertTrue(zen.isRevealed)
    }

    fun `test one that closes the search bar`() {
        EditorSearchSession.start(editor, project)

        escape()
        assertNull("Esc still does its job", EditorSearchSession.get(editor))
        escape()
        assertFalse(zen.isRevealed)
        escape()
        assertTrue("the two after it count", zen.isRevealed)
    }

    fun `test one from a tool window, where the first takes the focus to the editor`() {
        focusInToolWindow { focusOwner = editor.contentComponent }
        editor.selectionModel.setSelection(0, 5)
        zen.toggleRevealed()

        escape()
        assertTrue(zen.isRevealed)
        escape()
        assertFalse("even though it had a selection to clear", zen.isRevealed)
    }

    fun `test one that a program in the terminal gets`() {
        focusInToolWindow { }
        zen.toggleRevealed()

        repeat(4) {
            escape()
            assertTrue("so you can press it twice in vim", zen.isRevealed)
        }
    }

    fun `test one in a terminal in an editor tab`() {
        val terminal = EditorFactory.getInstance().createEditor(editor.document, project, EditorKind.CONSOLE)
        try {
            focusOwner = terminal.contentComponent
            repeat(4) {
                escape()
                assertFalse(zen.isRevealed)
            }
        } finally {
            EditorFactory.getInstance().releaseEditor(terminal)
        }
    }

    fun `test it can be switched off, and does nothing outside zen mode`() {
        settings.change { it.copy(doubleEscape = false) }
        doubleEscape()
        assertFalse(zen.isRevealed)
        settings.change { it.copy(doubleEscape = true) }
        doubleEscape()
        assertTrue(zen.isRevealed)

        leave()
        doubleEscape()
        assertFalse(zen.isRevealed)
    }

    /** Has the focus in a tool window. There, something consumes Esc and then does [onEscape]. */
    private fun focusInToolWindow(onEscape: () -> Unit) {
        val toolWindow = toolWindow("Terminal", BOTTOM, visible = false)
        toolWindow.activate(null)
        val inside = JPanel()
        toolWindow.component.add(inside)
        focusOwner = inside
        IdeEventQueue.getInstance().addDispatcher(consumeEscape { if (focusOwner === inside) onEscape() }, testRootDisposable)
    }

    private fun consumeEscape(then: () -> Unit) = object : IdeEventQueue.NonLockedEventDispatcher {
        override fun dispatch(e: AWTEvent): Boolean {
            if (e is KeyEvent && e.id == KeyEvent.KEY_PRESSED && e.keyCode == KeyEvent.VK_ESCAPE) {
                e.consume()
                then()
            }
            return false
        }
    }
}
