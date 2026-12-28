package nz.adjmunro.toolbelt.zen

import com.intellij.codeInsight.daemon.impl.IntentionsUI
import com.intellij.ide.IdeEventQueue
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.ex.AnActionListener
import com.intellij.openapi.application.ApplicationManager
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
import com.intellij.ui.speedSearch.SpeedSearchSupply
import java.awt.AWTEvent
import java.awt.Component
import java.awt.Dialog
import java.awt.KeyboardFocusManager
import java.awt.Window
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import javax.swing.JComponent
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
 *
 * With a file open it doesn't count in a tool window either. Without one there is no code to go back to, so there it
 * can leave, or you could be stuck.
 *
 * IdeaVim takes every Esc in an editor. When Vim has no use for it either, it asks for the IDE's own Esc. That one counts.
 */
internal class ZenKeys(private val zen: ZenMode) {
    /** An Esc that may count, as things were before the IDE dealt with it. */
    private class Press(
        val focus: Component?,
        val editor: Editor?,
        /** Whether it was pressed in a main window that zen mode would leave an open file in. */
        val canTurnOn: Boolean,
        /** Whether it was pressed in a main window with no file open, where it can only be for leaving. */
        val isStranded: Boolean,
    )

    /** The first Esc, or null if there hasn't been one that counts. */
    private var first: Press? = null
    private var down = false
    private var last = 0L

    /** The one that is being dealt with now. Null if it can't count, or if the key is only being held down. */
    private var current: Press? = null

    /** Whether IdeaVim had nothing of its own to cancel when it took the current one. Null if it didn't take it. */
    private var isVimIdle: Boolean? = null

    /** A test can't show a window, so it says which one is a project's main window. */
    var mainWindow: (Project) -> Window? = { WindowManager.getInstance().getFrame(it) }

    fun listen(parent: Disposable) {
        val queue = IdeEventQueue.getInstance()
        // Not a dispatcher, because an open popup gets its keys before those.
        queue.addPreprocessor({ before(it); false }, parent)
        queue.addPostprocessor({ after(it); false }, parent)
        ApplicationManager.getApplication().messageBus.connect(parent).subscribe(AnActionListener.TOPIC, object : AnActionListener {
            override fun beforeActionPerformed(action: AnAction, event: AnActionEvent) = taken(action)
        })
    }

    /** What the IDE's chain said while the IDE was still choosing an action is no sign of what that action does. */
    private fun taken(action: AnAction) {
        val editor = current?.editor ?: return
        if (!IdeaVim.takesKeysWith(action)) return
        EscapeWithNothingToDo.forget()
        // It clears some selections itself before it asks the IDE.
        isVimIdle = !editor.selectionModel.hasSelection(true) && IdeaVim.isIdle(action)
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
                    isVimIdle = null
                    EscapeWithNothingToDo.forget()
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
        if (!hadNothingToDo(press, e)) return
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

    /** Whether nothing had a use for it, as far as can be told once the IDE has dealt with it. */
    private fun hadNothingToDo(press: Press, e: KeyEvent): Boolean {
        // Outside the editor area the IDE consumes every Esc to put the focus back in it, even with no editor to go to.
        val untaken = press.isStranded || !e.isConsumed
        // Not consumed is too weak a sign in an editor: some things take the key and leave it like that. Such a key
        // never gets to the IDE's chain. Hiding a light bulb consumes it, which is no job.
        // IdeaVim consumes it too. It can use the key and still run the chain, so what the chain says isn't enough then.
        return when {
            press.editor == null -> untaken
            isVimIdle == false -> false
            else -> EscapeWithNothingToDo.happened || EscapeWithNothingToDo.found && (untaken || isVimIdle == true)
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
        if (project == null) return Press(null, editor = null, canTurnOn = false, isStranded = false)
        if (focus == null) return Press(null, editor = null, canTurnOn = false, isStranded = !showsAFile(project, window))
        val editor = EditorFactory.getInstance().allEditors.firstOrNull { it.contentComponent === focus }
        // A terminal can also sit in an editor tab.
        if (editor?.editorKind == EditorKind.CONSOLE) return null
        val showsAFile = showsAFile(project, window)
        val toolWindow = toolWindowWith(project, focus)
        if (showsAFile) {
            if (toolWindow != null) return null
        } else {
            // Being consumed says nothing here, so what takes Esc for a job of its own has to be ruled out now.
            val searching = (focus as? JComponent)?.let(SpeedSearchSupply::getSupply)?.isPopupActive == true
            if (searching || toolWindow == TERMINAL || isTerminal(focus)) return null
        }
        return Press(focus, editor, canTurnOn = showsAFile, isStranded = !showsAFile)
    }

    /** By name, because the plugin's class loader may not reach the terminal widget's library. */
    private fun isTerminal(component: Component): Boolean =
        generateSequence<Class<*>>(component.javaClass) { it.superclass }.any { it.name == TERMINAL_PANEL }

    /** The id of the tool window that [focus] is in, if it is in one. */
    private fun toolWindowWith(project: Project, focus: Component): String? {
        val manager = ToolWindowManager.getInstance(project)
        return manager.toolWindowIdSet.firstOrNull {
            val toolWindow = manager.getToolWindow(it)
            toolWindow != null && toolWindow.isVisible && SwingUtilities.isDescendingFrom(focus, toolWindow.component)
        }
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

        /** The id of the Terminal plugin's tool window. */
        const val TERMINAL = "Terminal"

        /** What the classic terminal draws on, wherever it is. */
        const val TERMINAL_PANEL = "com.jediterm.terminal.ui.TerminalPanel"
    }
}

/**
 * Tells whether Esc had anything to do in an editor, without a list of what it can close.
 *
 * The IDE has a chain of handlers for Esc: suggestions, templates, hints, highlights, debugger choices and more. This is
 * the first link, so it can ask the rest whether any of them has something to close, before one of them does. Asking later
 * isn't enough, because some close their thing and then pass the key on as if they hadn't.
 *
 * With nothing to do, the IDE only asks the chain and doesn't run it.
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
        next.isEnabled(editor, caret, dataContext).also { found = !it }

    companion object {
        /** Whether the chain ran for the latest Esc and had nothing to do. EDT only. */
        var happened = false

        /** Whether it was asked and had nothing to do. The IDE asks off the EDT. */
        @Volatile
        var found = false

        fun forget() {
            happened = false
            found = false
        }
    }
}
