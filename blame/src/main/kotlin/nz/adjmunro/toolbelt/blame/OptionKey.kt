package nz.adjmunro.toolbelt.blame

import com.intellij.ide.IdeEventQueue
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.components.Service
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.awt.AWTEvent
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import java.awt.event.WindowEvent
import kotlin.time.Duration.Companion.milliseconds

/**
 * Whether ⌥ (Alt) is being held on its own. It stops counting as soon as another key or a mouse button
 * joins in, until it is pressed afresh. Only watches events, never consumes one.
 */
@Service
class OptionKey(private val scope: CoroutineScope) {
    private val heldFlow = MutableStateFlow(false)
    val held: StateFlow<Boolean> = heldFlow.asStateFlow()

    // Only touched on the EDT.
    private var down = false
    private var pending: Job? = null

    init {
        val watcher = object : IdeEventQueue.NonLockedEventDispatcher {
            override fun dispatch(e: AWTEvent): Boolean {
                watch(e)
                return false
            }
        }
        IdeEventQueue.getInstance().addDispatcher(watcher, scope)
    }

    private fun watch(e: AWTEvent) {
        when (e) {
            is KeyEvent -> when {
                e.keyCode == KeyEvent.VK_ALT && e.id == KeyEvent.KEY_PRESSED -> pressed(e)
                e.keyCode == KeyEvent.VK_ALT && e.id == KeyEvent.KEY_RELEASED -> released()
                e.id == KeyEvent.KEY_PRESSED -> usedForSomethingElse()
            }
            is MouseEvent -> when {
                // The release went to another application or a native dialog.
                down && e.modifiersEx and InputEvent.ALT_DOWN_MASK == 0 -> released()
                e.id == MouseEvent.MOUSE_PRESSED -> usedForSomethingElse()
            }
            is WindowEvent -> if (e.id == WindowEvent.WINDOW_LOST_FOCUS || e.id == WindowEvent.WINDOW_DEACTIVATED) released()
        }
    }

    private fun pressed(e: KeyEvent) {
        // Some systems repeat the press while the key is down.
        if (down) return
        down = true
        if (e.modifiersEx and OTHERS != 0) return
        // A short wait keeps the text still when ⌥ starts a shortcut, such as ⌥← to move by a word.
        pending = scope.launch(Dispatchers.EDT + ModalityState.any().asContextElement()) {
            delay(HOLD_DELAY)
            heldFlow.value = true
        }
    }

    private fun released() {
        down = false
        usedForSomethingElse()
    }

    private fun usedForSomethingElse() {
        pending?.cancel()
        pending = null
        heldFlow.value = false
    }

    companion object {
        val HOLD_DELAY = 150.milliseconds

        private const val OTHERS = InputEvent.SHIFT_DOWN_MASK or InputEvent.CTRL_DOWN_MASK or InputEvent.META_DOWN_MASK or
            InputEvent.BUTTON1_DOWN_MASK or InputEvent.BUTTON2_DOWN_MASK or InputEvent.BUTTON3_DOWN_MASK
    }
}
