package dev.toolbelt.zen

import com.intellij.ide.IdeEventQueue
import com.intellij.openapi.Disposable
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.wm.ToolWindowManager
import java.awt.AWTEvent
import java.awt.Dialog
import java.awt.KeyboardFocusManager
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import javax.swing.MenuSelectionManager
import javax.swing.SwingUtilities

/**
 * Watches for double Esc while zen mode is on. Consumes nothing, so each Esc still does its normal job.
 *
 * An Esc with a job to do doesn't count. Rather than list all those jobs, this looks at each event before and after
 * the IDE has dealt with it: if someone consumed it, it had one. The exception is an Esc that only moves the focus
 * from a tool window to the editor. That one counts, so double Esc also hides the tool window you are in.
 *
 * In a terminal Esc belongs to the program that runs there, and the focus stays where it is. So it never counts,
 * and pressing it twice in vim does nothing here.
 */
internal class ZenKeys(private val zen: ZenMode) {
    private enum class Focus { TOOL_WINDOW, ELSEWHERE, BUSY }

    /** Where the focus was at the first Esc, or null if there hasn't been one that counts. */
    private var first: Focus? = null
    private var released = false
    private var last = 0L

    /** Where the focus was before the event that is being dealt with now. */
    private var focus = Focus.BUSY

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
                if (e.id == KeyEvent.KEY_PRESSED) focus = focus() else released = true
            }
        }
    }

    private fun after(e: AWTEvent) {
        if (e !is KeyEvent || e.id != KeyEvent.KEY_PRESSED || e.keyCode != KeyEvent.VK_ESCAPE) return
        val first = first
        // Holding the key down sends more presses, and those aren't new ones.
        val held = first != null && !released
        this.first = null
        released = false
        if (held || e.modifiersEx != 0 || focus == Focus.BUSY || !ZenSettings.getInstance().state.doubleEscape) return
        when {
            // It may have moved the focus, or closed something in the tool window. The next Esc shows which.
            focus == Focus.TOOL_WINDOW -> this.first = focus
            // Coming from a tool window it is the second one, even if it also clears a selection in the editor.
            first == Focus.TOOL_WINDOW || first != null && !e.isConsumed -> zen.toggleRevealed()
            !e.isConsumed -> this.first = focus
        }
    }

    private fun focus(): Focus {
        // A popup closes without consuming the event.
        if (IdeEventQueue.getInstance().isPopupActive || MenuSelectionManager.defaultManager().selectedPath.isNotEmpty()) return Focus.BUSY
        val keyboard = KeyboardFocusManager.getCurrentKeyboardFocusManager()
        if ((keyboard.focusedWindow as? Dialog)?.isModal == true) return Focus.BUSY
        val owner = keyboard.focusOwner ?: return Focus.ELSEWHERE
        for (project in ProjectManager.getInstance().openProjects) {
            val manager = ToolWindowManager.getInstance(project)
            for (id in manager.toolWindowIdSet) {
                val toolWindow = manager.getToolWindow(id) ?: continue
                if (toolWindow.isVisible && SwingUtilities.isDescendingFrom(owner, toolWindow.component)) return Focus.TOOL_WINDOW
            }
        }
        // A terminal can also sit in an editor tab.
        val console = EditorFactory.getInstance().allEditors.any { it.contentComponent === owner && it.editorKind == EditorKind.CONSOLE }
        return if (console) Focus.BUSY else Focus.ELSEWHERE
    }

    private companion object {
        /** Milliseconds between a press and its release, and up to the next press. The IDE allows the same for double ⇧. */
        const val GAP = 300
    }
}
