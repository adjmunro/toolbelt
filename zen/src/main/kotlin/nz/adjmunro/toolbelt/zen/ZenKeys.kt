package nz.adjmunro.toolbelt.zen

import com.intellij.codeInsight.daemon.impl.IntentionsUI
import com.intellij.ide.IdeEventQueue
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.editor.Caret
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.editor.actionSystem.EditorActionHandler
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.wm.ToolWindowManager
import java.awt.AWTEvent
import java.awt.Component
import java.awt.Dialog
import java.awt.KeyboardFocusManager
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import javax.swing.MenuSelectionManager
import javax.swing.SwingUtilities

/**
 * Watches for double Esc while zen mode is on. Consumes nothing, so each Esc still does its normal job.
 *
 * An Esc that closed something doesn't count. One that only moved the focus from a tool window to the editor does,
 * so double Esc also hides the tool window you are in.
 *
 * In a terminal Esc belongs to the program that runs there, and the focus stays where it is. So it never counts,
 * and pressing it twice in vim does nothing here.
 */
internal class ZenKeys(private val zen: ZenMode) {
    private enum class Place { TOOL_WINDOW, EDITOR, OTHER }

    /** An Esc, as things were before the IDE dealt with it. */
    private class Press(val place: Place, val focus: Component?)

    /** The first Esc, or null if there hasn't been one that counts. */
    private var first: Press? = null
    private var down = false
    private var last = 0L

    /** The one that is being dealt with now. Null if something else gets it, or if the key is only being held down. */
    private var current: Press? = null

    fun listen(parent: Disposable) {
        val queue = IdeEventQueue.getInstance()
        // Not a dispatcher, because an open popup gets its keys before those.
        queue.addPreprocessor({ before(it); false }, parent)
        queue.addPostprocessor({ after(it); false }, parent)
    }

    private fun before(e: AWTEvent) {
        when {
            e.id == MouseEvent.MOUSE_PRESSED -> first = null
            e !is KeyEvent || e.id == KeyEvent.KEY_TYPED -> Unit
            e.keyCode != KeyEvent.VK_ESCAPE -> if (e.id == KeyEvent.KEY_PRESSED) first = null
            else -> {
                if (e.`when` - last > GAP) first = null
                last = e.`when`
                if (e.id == KeyEvent.KEY_PRESSED) {
                    current = if (down) null else press()
                    EscapeWithNothingToDo.happened = false
                }
                down = e.id == KeyEvent.KEY_PRESSED
            }
        }
    }

    private fun after(e: AWTEvent) {
        if (e !is KeyEvent || e.id != KeyEvent.KEY_PRESSED || e.keyCode != KeyEvent.VK_ESCAPE) return
        val first = first
        val press = current
        this.first = null
        current = null
        if (press == null || e.modifiersEx != 0 || !ZenSettings.getInstance().state.doubleEscape) return
        when {
            // It moved the focus, or it closed something in there. The next Esc shows which.
            press.place == Place.TOOL_WINDOW -> this.first = press
            // The focus has come from a tool window, so this is the second one, whatever else it does.
            first?.place == Place.TOOL_WINDOW -> zen.toggleRevealed()
            // Hiding a light bulb consumes it too.
            e.isConsumed && !(press.place == Place.EDITOR && EscapeWithNothingToDo.happened) -> Unit
            // The first one may have closed what had the focus then, such as a diff.
            first != null && first.focus === press.focus -> zen.toggleRevealed()
            else -> this.first = press
        }
    }

    private fun press(): Press? {
        if (IdeEventQueue.getInstance().isPopupActive || MenuSelectionManager.defaultManager().selectedPath.isNotEmpty()) return null
        val keyboard = KeyboardFocusManager.getCurrentKeyboardFocusManager()
        if ((keyboard.focusedWindow as? Dialog)?.isModal == true) return null
        val focus = keyboard.focusOwner ?: return Press(Place.OTHER, null)
        for (project in ProjectManager.getInstance().openProjects) {
            val manager = ToolWindowManager.getInstance(project)
            for (id in manager.toolWindowIdSet) {
                val toolWindow = manager.getToolWindow(id) ?: continue
                if (toolWindow.isVisible && SwingUtilities.isDescendingFrom(focus, toolWindow.component)) return Press(Place.TOOL_WINDOW, focus)
            }
        }
        val editor = EditorFactory.getInstance().allEditors.firstOrNull { it.contentComponent === focus }
        // A terminal can also sit in an editor tab.
        if (editor?.editorKind == EditorKind.CONSOLE) return null
        return Press(if (editor == null) Place.OTHER else Place.EDITOR, focus)
    }

    private companion object {
        /** Milliseconds between a press and its release, and up to the next press. The IDE allows the same for double ⇧. */
        const val GAP = 300
    }
}

/**
 * Tells whether Esc had anything to do in an editor, without a list of what it can close.
 *
 * The IDE has a chain of handlers for Esc: suggestions, templates, hints, highlights, debugger choices and more. This is
 * the first link, so it can ask the rest whether any of them has something to close, before one of them does. Asking later
 * isn't enough, because some close their thing and then pass the key on as if they hadn't.
 */
internal class EscapeWithNothingToDo(private val next: EditorActionHandler) : EditorActionHandler() {
    override fun doExecute(editor: Editor, caret: Caret?, dataContext: DataContext?) {
        val project = editor.project
        if (project != null && ZenMode.getInstance().isOn) {
            // Esc hides the light bulb whatever else it does. There nearly always is one, so it mustn't look like a job.
            IntentionsUI.getInstance(project).hide()
            happened = !next.isEnabled(editor, caret, dataContext)
        }
        next.execute(editor, caret, dataContext)
    }

    override fun isEnabledForCaret(editor: Editor, caret: Caret, dataContext: DataContext?): Boolean =
        next.isEnabled(editor, caret, dataContext)

    companion object {
        /** About the latest Esc. EDT only. */
        var happened = false
    }
}
