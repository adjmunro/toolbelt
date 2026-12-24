package dev.toolbelt.mismatch

import com.intellij.codeInsight.hint.TooltipController
import com.intellij.codeInsight.hint.TooltipGroup
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.event.EditorMouseEvent
import com.intellij.openapi.editor.event.EditorMouseMotionListener
import java.awt.Point
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Shows both types in full while the mouse rests on a hint. */
class MismatchMouseListener : EditorMouseMotionListener {
    override fun mouseMoved(e: EditorMouseEvent) {
        val inlay = e.inlay?.takeIf { it.renderer is MismatchRenderer }
        // This runs for every mouse move in every editor, so don't create the service for nothing.
        if (inlay == null && !MismatchTooltip.active) return
        service<MismatchTooltip>().hover(inlay, e)
    }
}

@Service
class MismatchTooltip(private val scope: CoroutineScope) {
    private var hovered: Inlay<*>? = null
    private var pending: Job? = null

    fun hover(inlay: Inlay<*>?, event: EditorMouseEvent) {
        if (inlay === hovered) return
        pending?.cancel()
        if (hovered != null) TooltipController.getInstance().cancelTooltip(GROUP, event.mouseEvent, true)
        hovered = inlay
        active = inlay != null
        if (inlay == null) return
        pending = scope.launch(Dispatchers.EDT) {
            delay(DELAY)
            show(inlay)
        }
    }

    private fun show(inlay: Inlay<*>) {
        val bounds = inlay.bounds ?: return
        val hint = (inlay.renderer as MismatchRenderer).hint
        TooltipController.getInstance()
            .showTooltip(inlay.editor, Point(bounds.x + bounds.height, bounds.y + bounds.height), hint.tooltip, false, GROUP)
    }

    companion object {
        private val GROUP = TooltipGroup("dev.toolbelt.mismatch", 0)
        private val DELAY = 300.milliseconds

        /** Whether the mouse was last seen on a hint. EDT only. */
        var active: Boolean = false
            private set
    }
}
