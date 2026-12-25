package dev.toolbelt.zen

import com.intellij.codeInsight.lookup.LookupManager
import com.intellij.codeInsight.template.TemplateManager
import com.intellij.find.EditorSearchSession
import com.intellij.ide.IdeEventQueue
import com.intellij.openapi.Disposable
import com.intellij.openapi.editor.Editor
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
 * An Esc that closed something doesn't count. One that only moved the focus from a tool window to the editor does,
 * so double Esc also hides the tool window you are in.
 *
 * In a terminal Esc belongs to the program that runs there, and the focus stays where it is. So it never counts,
 * and pressing it twice in vim does nothing here.
 */
internal class ZenKeys(private val zen: ZenMode) {
    private enum class Focus {
        TOOL_WINDOW,
        /** A code editor in which Esc has nothing to close. */
        IDLE_EDITOR,
        /** A code editor with a selection or the like. */
        BUSY_EDITOR,
        /** Behind a popup or a dialog, or in a terminal in an editor tab. */
        TAKEN,
        OTHER,
    }

    /** Where the focus was at the first Esc, or null if there hasn't been one that counts. */
    private var first: Focus? = null
    private var released = false
    private var last = 0L

    /** Where the focus was before the event that is being dealt with now. */
    private var focus = Focus.TAKEN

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
        if (held || e.modifiersEx != 0 || !ZenSettings.getInstance().state.doubleEscape) return
        val counts = when (focus) {
            // It moved the focus, or it closed something in there. The next Esc shows which.
            Focus.TOOL_WINDOW -> true
            // Not whether the event was consumed. Hiding a light bulb consumes it, and there nearly always is one.
            Focus.IDLE_EDITOR -> true
            // Coming from a tool window this is the second one, whatever else it does.
            Focus.BUSY_EDITOR -> first == Focus.TOOL_WINDOW
            Focus.OTHER -> !e.isConsumed
            Focus.TAKEN -> false
        }
        if (!counts) return
        if (first != null && focus != Focus.TOOL_WINDOW) zen.toggleRevealed() else this.first = focus
    }

    private fun focus(): Focus {
        if (IdeEventQueue.getInstance().isPopupActive || MenuSelectionManager.defaultManager().selectedPath.isNotEmpty()) return Focus.TAKEN
        val keyboard = KeyboardFocusManager.getCurrentKeyboardFocusManager()
        if ((keyboard.focusedWindow as? Dialog)?.isModal == true) return Focus.TAKEN
        val owner = keyboard.focusOwner ?: return Focus.OTHER
        for (project in ProjectManager.getInstance().openProjects) {
            val manager = ToolWindowManager.getInstance(project)
            for (id in manager.toolWindowIdSet) {
                val toolWindow = manager.getToolWindow(id) ?: continue
                if (toolWindow.isVisible && SwingUtilities.isDescendingFrom(owner, toolWindow.component)) return Focus.TOOL_WINDOW
            }
        }
        val editor = EditorFactory.getInstance().allEditors.firstOrNull { it.contentComponent === owner } ?: return Focus.OTHER
        return when {
            editor.editorKind == EditorKind.CONSOLE -> Focus.TAKEN
            escapeCloses(editor) -> Focus.BUSY_EDITOR
            else -> Focus.IDLE_EDITOR
        }
    }

    private fun escapeCloses(editor: Editor): Boolean =
        editor.selectionModel.hasSelection() ||
            editor.caretModel.caretCount > 1 ||
            LookupManager.getActiveLookup(editor) != null ||
            EditorSearchSession.get(editor) != null ||
            editor.project?.let { TemplateManager.getInstance(it).getActiveTemplate(editor) } != null

    private companion object {
        /** Milliseconds between a press and its release, and up to the next press. The IDE allows the same for double ⇧. */
        const val GAP = 300
    }
}
