package nz.adjmunro.toolbelt.gradlefiles

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.SerializablePersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service
import com.intellij.util.messages.Topic
import com.intellij.util.xmlb.annotations.OptionTag

internal fun interface FollowEditorListener {
    fun followEditorChanged(on: Boolean)

    companion object {
        @JvmField
        @Topic.AppLevel
        val TOPIC: Topic<FollowEditorListener> = Topic(FollowEditorListener::class.java, Topic.BroadcastDirection.NONE)
    }
}

@Service
@State(name = "ToolbeltGradleFiles", storages = [Storage("toolbelt.xml")])
class GradleFilesSettings : SerializablePersistentStateComponent<GradleFilesSettings.Data>(Data()) {
    // Without OptionTag a val is silently left out of the saved file.
    data class Data(@JvmField @field:OptionTag val followEditor: Boolean = true)

    var followEditor: Boolean
        get() = state.followEditor
        set(value) {
            if (value == state.followEditor) return
            updateState { it.copy(followEditor = value) }
            ApplicationManager.getApplication().messageBus.syncPublisher(FollowEditorListener.TOPIC).followEditorChanged(value)
        }

    companion object {
        fun getInstance(): GradleFilesSettings = service()
    }
}
