package dev.toolbelt.zen

import com.intellij.codeInsight.lookup.LookupManager
import com.intellij.find.EditorSearchSession
import com.intellij.ide.IdeEventQueue
import com.intellij.openapi.Disposable
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.ProjectManager
import com.intellij.ui.speedSearch.SpeedSearchSupply
import java.awt.AWTEvent
import java.awt.Dialog
import java.awt.KeyboardFocusManager
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import java.awt.event.WindowEvent
import javax.swing.JComponent
import javax.swing.MenuSelectionManager

/** Watches the keyboard while zen mode is on. Sees each event before the IDE does, and consumes none. */
internal class ZenKeys(private val zen: ZenMode) {
    private val doubleEscape = DoubleEscape()
    private val settings get() = ZenSettings.getInstance().state

    fun listen(parent: Disposable) {
        // Not a dispatcher, because an open popup gets its keys before those.
        IdeEventQueue.getInstance().addPreprocessor({ watch(it); false }, parent)
    }

    private fun watch(e: AWTEvent) {
        when (e) {
            // On a Mac, caps lock is "pressed" when the light goes on and "released" when it goes off.
            is KeyEvent -> if (e.keyCode == KeyEvent.VK_CAPS_LOCK) zen.checkCapsLock() else key(e)
            is MouseEvent -> if (e.id == MouseEvent.MOUSE_PRESSED) doubleEscape.reset()
            // It may have changed while another app had the focus.
            is WindowEvent -> if (e.id == WindowEvent.WINDOW_ACTIVATED) zen.checkCapsLock()
        }
    }

    private fun key(e: KeyEvent) {
        when (settings.revealKey) {
            RevealKey.CAPS_LOCK -> if (settings.keepLowerCase) lowerCase(e)
            RevealKey.DOUBLE_ESCAPE -> if (doubleEscape.completedBy(e, ::escapeClosesSomething)) zen.toggleRevealed()
            RevealKey.NONE -> Unit
        }
    }

    private fun lowerCase(e: KeyEvent) {
        val typed = e.keyChar
        // With ⌘ or ⌃ it is a shortcut, not a letter.
        if (!typed.isUpperCase() || e.modifiersEx and (InputEvent.SHIFT_DOWN_MASK or InputEvent.META_DOWN_MASK or InputEvent.CTRL_DOWN_MASK) != 0) return
        // ⌥ also makes capitals that aren't caps lock's doing, such as Ω for ⌥Z. Those aren't Latin letters.
        if (e.modifiersEx and InputEvent.ALT_DOWN_MASK != 0 && Character.UnicodeScript.of(typed.code) != Character.UnicodeScript.LATIN) return
        if (CapsLock.isOn()) e.keyChar = typed.lowercaseChar()
    }

    private fun escapeClosesSomething(): Boolean {
        if (IdeEventQueue.getInstance().isPopupActive) return true
        if (MenuSelectionManager.defaultManager().selectedPath.isNotEmpty()) return true
        val focus = KeyboardFocusManager.getCurrentKeyboardFocusManager()
        if ((focus.focusedWindow as? Dialog)?.isModal == true) return true
        if ((focus.focusOwner as? JComponent)?.let { SpeedSearchSupply.getSupply(it) } != null) return true
        return ProjectManager.getInstance().openProjects.any { project ->
            !project.isDisposed && (LookupManager.getInstance(project).activeLookup != null ||
                FileEditorManager.getInstance(project).selectedTextEditor?.let { EditorSearchSession.get(it) } != null)
        }
    }
}

/** Two presses of Esc in quick succession, with no other key or click in between. */
internal class DoubleEscape {
    private enum class Step { NONE, PRESSED, RELEASED }

    private var step = Step.NONE
    private var last = 0L

    fun reset() {
        step = Step.NONE
    }

    /** Whether [e] is the second press. An Esc for which [closesSomething] is true starts nothing and ends nothing. */
    fun completedBy(e: KeyEvent, closesSomething: () -> Boolean): Boolean {
        // It only repeats a press that was already seen.
        if (e.id == KeyEvent.KEY_TYPED) return false
        if (e.keyCode != KeyEvent.VK_ESCAPE) {
            if (e.id == KeyEvent.KEY_PRESSED) reset()
            return false
        }
        val inTime = e.`when` - last <= GAP
        last = e.`when`
        if (e.id == KeyEvent.KEY_RELEASED) {
            step = if (step == Step.PRESSED && inTime) Step.RELEASED else Step.NONE
            return false
        }
        if (e.modifiersEx != 0 || closesSomething()) {
            reset()
            return false
        }
        val second = step == Step.RELEASED && inTime
        // Holding the key down sends more presses, and those must not count as new ones.
        val held = step == Step.PRESSED
        step = if (second || held) Step.NONE else Step.PRESSED
        return second
    }

    private companion object {
        /** Milliseconds between one step and the next, the same as the IDE allows for double ⇧. */
        const val GAP = 300
    }
}
