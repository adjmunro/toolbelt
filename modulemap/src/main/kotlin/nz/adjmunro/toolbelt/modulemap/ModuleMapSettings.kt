package nz.adjmunro.toolbelt.modulemap

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.SerializablePersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service
import com.intellij.util.messages.Topic
import com.intellij.util.xmlb.annotations.OptionTag

internal fun interface ShowTestsListener {
    fun showTestsChanged(on: Boolean)

    companion object {
        @JvmField
        @Topic.AppLevel
        val TOPIC: Topic<ShowTestsListener> = Topic(ShowTestsListener::class.java, Topic.BroadcastDirection.NONE)
    }
}

@Service
@State(name = "ToolbeltModuleMap", storages = [Storage("toolbelt.xml")])
class ModuleMapSettings : SerializablePersistentStateComponent<ModuleMapSettings.Data>(Data()) {
    // Without OptionTag a val is silently left out of the saved file.
    data class Data(@JvmField @field:OptionTag val showTests: Boolean = false)

    var showTests: Boolean
        get() = state.showTests
        set(value) {
            if (value == state.showTests) return
            updateState { it.copy(showTests = value) }
            ApplicationManager.getApplication().messageBus.syncPublisher(ShowTestsListener.TOPIC).showTestsChanged(value)
        }

    companion object {
        fun getInstance(): ModuleMapSettings = service()
    }
}
