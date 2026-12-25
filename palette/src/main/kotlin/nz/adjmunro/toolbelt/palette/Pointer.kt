package nz.adjmunro.toolbelt.palette

import com.intellij.openapi.util.SystemInfo
import com.intellij.ui.mac.foundation.Foundation
import java.awt.MouseInfo
import java.awt.Point
import java.awt.event.InputEvent
import java.awt.event.MouseEvent

/** Where the mouse is, and whether the main button and ⇧ are down. */
internal data class Pointer(val at: Point, val down: Boolean, val shift: Boolean) {
    companion object {
        fun of(event: MouseEvent) = Pointer(
            event.locationOnScreen,
            event.id != MouseEvent.MOUSE_RELEASED && event.modifiersEx and InputEvent.BUTTON1_DOWN_MASK != 0,
            event.isShiftDown,
        )

        /**
         * Asks macOS, because Java hears nothing while a window is dragged by its title bar. Needs no permission. Null where
         * it can't be asked, and then such a window can't be snapped.
         */
        fun ofSystem(): Pointer? {
            if (!SystemInfo.isMac) return null
            val at = MouseInfo.getPointerInfo()?.location ?: return null
            val buttons = Foundation.invoke("NSEvent", "pressedMouseButtons").toLong()
            val modifiers = Foundation.invoke("NSEvent", "modifierFlags").toLong()
            return Pointer(at, buttons and 1 != 0L, modifiers and SHIFT != 0L)
        }

        /** NSEventModifierFlagShift */
        private const val SHIFT = 1L shl 17
    }
}
