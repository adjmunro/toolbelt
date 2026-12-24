package dev.toolbelt.blame

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.SerializablePersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service
import com.intellij.util.messages.Topic

/** Everything on the Git Blame page except the status bar tick box, which [StatusBarSwitch] owns. */
@Service
@State(name = "ToolbeltBlame", storages = [Storage("toolbelt.xml")])
class BlameSettings : SerializablePersistentStateComponent<BlameSettings.Data>(Data()) {
    data class Data(
        @JvmField val inline: Boolean = true,
        @JvmField val relativeDates: Boolean = true,
        @JvmField val showAuthor: Boolean = true,
        @JvmField val showDate: Boolean = true,
        @JvmField val showMessage: Boolean = true,
        @JvmField val maxMessageLength: Int = 60,
    )

    fun change(edit: (Data) -> Data) {
        val old = state
        val new = updateState(edit)
        if (new != old) ApplicationManager.getApplication().messageBus.syncPublisher(CHANGED).run()
    }

    companion object {
        val MESSAGE_LENGTHS = 10..500

        /** Fired after a change, on the thread that made it. */
        @Topic.AppLevel
        val CHANGED: Topic<Runnable> = Topic("Toolbelt blame settings", Runnable::class.java, Topic.BroadcastDirection.NONE)

        fun getInstance(): BlameSettings = service()
    }
}
