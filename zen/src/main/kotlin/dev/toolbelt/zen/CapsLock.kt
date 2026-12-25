package dev.toolbelt.zen

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import java.awt.Toolkit
import java.awt.event.KeyEvent

/** Reads the light on the caps lock key. Never changes it. */
@Service
internal class CapsLock {
    /** Only tests change it. Fails where there is no keyboard to ask, and then caps lock counts as off. */
    var read: () -> Boolean = {
        runCatching { Toolkit.getDefaultToolkit().getLockingKeyState(KeyEvent.VK_CAPS_LOCK) }.getOrDefault(false)
    }

    companion object {
        fun isOn(): Boolean = service<CapsLock>().read()
    }
}
