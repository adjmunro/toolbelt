package nz.adjmunro.toolbelt.gradlefiles

import com.intellij.openapi.components.SerializablePersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service
import com.intellij.util.xmlb.annotations.OptionTag

@Service
@State(name = "ToolbeltGradleFiles", storages = [Storage("toolbelt.xml")])
class GradleFilesSettings : SerializablePersistentStateComponent<GradleFilesSettings.Data>(Data()) {
    // Without OptionTag a val is silently left out of the saved file.
    data class Data(@JvmField @field:OptionTag val followEditor: Boolean = true)

    var followEditor: Boolean
        get() = state.followEditor
        set(value) { updateState { it.copy(followEditor = value) } }

    companion object {
        fun getInstance(): GradleFilesSettings = service()
    }
}
