package dev.toolbelt.zen

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.SerializablePersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service
import com.intellij.util.messages.Topic
import com.intellij.util.xmlb.annotations.OptionTag

/** What shows the hidden tool windows and hides them again. The action works whichever is chosen. */
internal enum class RevealKey { CAPS_LOCK, DOUBLE_ESCAPE, NONE }

/** The choices on the Zen Mode page. Whether zen mode is on isn't one of them, see [ZenFile]. */
@Service
@State(name = "ToolbeltZen", storages = [Storage("toolbelt.xml")])
internal class ZenSettings : SerializablePersistentStateComponent<ZenSettings.Data>(Data()) {
    // Without OptionTag the serialiser skips a read-only field, and the choice is lost on restart.
    data class Data(
        @JvmField @field:OptionTag val revealKey: RevealKey = RevealKey.CAPS_LOCK,
        @JvmField @field:OptionTag val keepLowerCase: Boolean = true,
        @JvmField @field:OptionTag val revealBars: Boolean = false,
        @JvmField @field:OptionTag val hideTabs: Boolean = false,
    )

    fun change(edit: (Data) -> Data) {
        val old = state
        val new = updateState(edit)
        if (new != old) ApplicationManager.getApplication().messageBus.syncPublisher(CHANGED).run()
    }

    companion object {
        /** Fired after a change, on the thread that made it. */
        @Topic.AppLevel
        val CHANGED: Topic<Runnable> = Topic("Toolbelt zen settings", Runnable::class.java, Topic.BroadcastDirection.NONE)

        fun getInstance(): ZenSettings = service()
    }
}
