package nz.adjmunro.toolbelt.mismatch

import com.intellij.codeInsight.hint.TooltipController
import com.intellij.codeInsight.hint.TooltipGroup
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.event.EditorMouseEvent
import com.intellij.openapi.editor.event.EditorMouseListener
import com.intellij.openapi.editor.event.EditorMouseMotionListener
import com.intellij.openapi.ui.popup.Balloon
import com.intellij.ui.HintHint
import java.awt.Point
import java.lang.ref.WeakReference
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Shows both types in full while the mouse rests on a hint. */
class MismatchMouseListener : EditorMouseMotionListener, EditorMouseListener {
    override fun mouseMoved(e: EditorMouseEvent) = hover(e.inlay?.takeIf { it.renderer is MismatchRenderer }, e)

    override fun mouseExited(e: EditorMouseEvent) = hover(null, e)

    private fun hover(inlay: Inlay<*>?, e: EditorMouseEvent) {
        // This runs for every mouse move in every editor, so don't create the service for nothing.
        if (inlay == null && !MismatchTooltip.active) return
        service<MismatchTooltip>().hover(inlay, e)
    }
}

@Service
class MismatchTooltip(private val scope: CoroutineScope) {
    // Weak, because closing the editor under the mouse sends no event.
    private var hovered = WeakReference<Inlay<*>>(null)
    private var pending: Job? = null

    fun hover(inlay: Inlay<*>?, event: EditorMouseEvent) {
        if (inlay != null && inlay === hovered.get()) return
        pending?.cancel()
        if (active) TooltipController.getInstance().cancelTooltip(GROUP, event.mouseEvent, true)
        hovered = WeakReference(inlay)
        active = inlay != null
        if (inlay == null) return
        pending = scope.launch(Dispatchers.EDT) {
            delay(DELAY)
            show(inlay)
        }
    }

    private fun show(inlay: Inlay<*>) {
        if (!inlay.isValid) return
        val bounds = inlay.bounds ?: return
        val hint = (inlay.renderer as MismatchRenderer).hint
        val point = Point(bounds.x + bounds.height, bounds.y + bounds.height)
        // The same kind of balloon as the IDE's own error tooltips, below the hint so that it doesn't cover it.
        val balloon = HintHint(inlay.editor, point)
            .setAwtTooltip(true).setPreferredPosition(Balloon.Position.below).setShowImmediately(true)
        TooltipController.getInstance().showTooltip(inlay.editor, point, hint.tooltip, ANY_WIDTH, false, GROUP, balloon)
    }

    companion object {
        private val GROUP = TooltipGroup("nz.adjmunro.toolbelt.mismatch", 0)
        private val DELAY = 300.milliseconds
        private const val ANY_WIDTH = 0

        /** Whether the mouse was last seen on a hint. EDT only. */
        var active: Boolean = false
            private set
    }
}
