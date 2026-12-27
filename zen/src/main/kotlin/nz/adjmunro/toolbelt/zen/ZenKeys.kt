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
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.WindowManager
import java.awt.AWTEvent
import java.awt.Component
import java.awt.Dialog
import java.awt.KeyboardFocusManager
import java.awt.Window
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import javax.swing.MenuSelectionManager
import javax.swing.SwingUtilities

/**
 * Watches for double Esc, which turns zen mode on and off. Consumes nothing, so each Esc still does its normal job.
 *
 * People press Esc all the time, so to count, both presses must have nothing at all to do. One that closed something,
 * or only took the focus from a tool window back to the code, is not one of them.
 *
 * In a terminal Esc belongs to the program that runs there. So it never counts, and pressing it twice in vim does
 * nothing here.
 */
internal class ZenKeys(private val zen: ZenMode) {
    /** An Esc that may count, as things were before the IDE dealt with it. */
    private class Press(
        val focus: Component?,
        val isInEditor: Boolean,
        /** Whether it was pressed in a main window that zen mode would leave an open file in. */
        val canTurnOn: Boolean,
    )

    /** The first Esc, or null if there hasn't been one that counts. */
    private var first: Press? = null
    private var down = false
    private var last = 0L

    /** The one that is being dealt with now. Null if it can't count, or if the key is only being held down. */
    private var current: Press? = null

    /** A test can't show a window, so it says which one is a project's main window. */
    var mainWindow: (Project) -> Window? = { WindowManager.getInstance().getFrame(it) }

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
                    current = if (down || !zen.listensForEscape) null else press()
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
        if (press == null || e.modifiersEx != 0 || !zen.listensForEscape) return
        // Something had a use for it. Hiding a light bulb consumes it too, which is no job.
        if (e.isConsumed && !(press.isInEditor && EscapeWithNothingToDo.happened)) return
        val leaving = zen.isWanted
        // Leaving has to work with no file open and nothing focused, or you could be stuck.
        if (!leaving && !press.canTurnOn) return
        // The first one may have closed what had the focus then, such as a diff.
        if (first != null && first.focus === press.focus && (leaving || first.canTurnOn)) {
            zen.switchSoon()
        } else {
            this.first = press
        }
    }

    /** Null if something else gets it: a popup, a dialog or another window, a tool window or a terminal. */
    private fun press(): Press? {
        if (IdeEventQueue.getInstance().isPopupActive || MenuSelectionManager.defaultManager().selectedPath.isNotEmpty()) return null
        val keyboard = KeyboardFocusManager.getCurrentKeyboardFocusManager()
        if ((keyboard.focusedWindow as? Dialog)?.isModal == true) return null
        val focus = keyboard.focusOwner
        val window = if (focus == null) keyboard.focusedWindow else focus as? Window ?: SwingUtilities.getWindowAncestor(focus)
        val project = window?.let { ProjectManager.getInstance().openProjects.firstOrNull { mainWindow(it) === window } }
        // A dialog, a palette, a diff or anything else with a window of its own.
        if (project == null && (focus != null || window != null)) return null
        if (focus == null || project == null) return Press(null, isInEditor = false, canTurnOn = false)
        val manager = ToolWindowManager.getInstance(project)
        for (id in manager.toolWindowIdSet) {
            val toolWindow = manager.getToolWindow(id) ?: continue
            if (toolWindow.isVisible && SwingUtilities.isDescendingFrom(focus, toolWindow.component)) return null
        }
        val editor = EditorFactory.getInstance().allEditors.firstOrNull { it.contentComponent === focus }
        // A terminal can also sit in an editor tab.
        if (editor?.editorKind == EditorKind.CONSOLE) return null
        return Press(focus, editor != null, showsAFile(project, window))
    }

    /** Files that are only open in other windows would leave this one empty. */
    private fun showsAFile(project: Project, window: Window?): Boolean =
        FileEditorManager.getInstance(project).selectedEditors.any {
            val its = SwingUtilities.getWindowAncestor(it.component)
            its == null || its === window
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
        if (project != null && ZenMode.getInstance().listensForEscape) {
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
