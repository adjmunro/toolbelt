package nz.adjmunro.toolbelt.canvas

import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.AnActionWrapper
import com.intellij.openapi.actionSystem.CustomShortcutSet
import com.intellij.openapi.actionSystem.KeyboardShortcut
import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.util.SystemInfoRt
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import javax.swing.KeyStroke

/** What the zoom buttons do. */
enum class Zoom { OUT, IN, ACTUAL_SIZE }

/** A zoom button, on the canvas that [canvasFor] finds. Each map registers its own three. */
abstract class ZoomAction(private val step: Zoom, private val canvasFor: (AnActionEvent) -> ItemCanvas<*, *>?) : DumbAwareAction() {
    // It asks the map what it shows.
    override fun getActionUpdateThread() = ActionUpdateThread.EDT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabled = canvasFor(e)?.canZoom(step) == true
    }

    override fun actionPerformed(e: AnActionEvent) {
        canvasFor(e)?.zoom(step)
    }
}

/**
 * The zoom buttons for the title bar of a map, after a separator. `ZoomOut`, `ZoomIn` and `ActualSize` are registered
 * under [prefix]. The keys for the first two are only those of [canvas], until [parent] goes: in the keymap they fold code.
 */
fun zoomButtons(canvas: ItemCanvas<*, *>, prefix: String, parent: Disposable): List<AnAction> {
    fun action(name: String) = ActionManager.getInstance().getAction("$prefix.$name")
    val key = if (SystemInfoRt.isMac) InputEvent.META_DOWN_MASK else InputEvent.CTRL_DOWN_MASK
    fun withKeys(name: String, vararg strokes: Pair<Int, Int>): AnAction {
        val shortcuts = strokes.map { (code, modifiers) -> KeyboardShortcut(KeyStroke.getKeyStroke(code, modifiers), null) }
        // A copy, as the keys of a registered action are the keymap's to set. A tooltip shows the first of them.
        return AnActionWrapper(action(name)).apply { registerCustomShortcutSet(CustomShortcutSet(*shortcuts.toTypedArray()), canvas, parent) }
    }
    return listOf(
        Separator.getInstance(),
        withKeys("ZoomOut", KeyEvent.VK_MINUS to key, KeyEvent.VK_SUBTRACT to key),
        // Some keyboards have a key for +. On others it is that of =, with or without Shift.
        withKeys("ZoomIn", KeyEvent.VK_PLUS to key, KeyEvent.VK_EQUALS to key, KeyEvent.VK_EQUALS to (key or InputEvent.SHIFT_DOWN_MASK), KeyEvent.VK_ADD to key),
        action("ActualSize"),
    )
}
