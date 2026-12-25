package nz.adjmunro.toolbelt.expectactual

import com.intellij.openapi.components.SerializablePersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service
import com.intellij.util.xmlb.annotations.OptionTag

@Service
@State(name = "ToolbeltExpectActual", storages = [Storage("toolbelt.xml")])
class ExpectActualSettings : SerializablePersistentStateComponent<ExpectActualSettings.Data>(Data()) {
    // Without OptionTag a val is silently left out of the saved file.
    data class Data(
        @JvmField @field:OptionTag val gutterIcons: Boolean = true,
        @JvmField @field:OptionTag val inspection: Boolean = true,
        @JvmField @field:OptionTag val testSourceSets: Boolean = true,
    )

    var gutterIcons: Boolean
        get() = state.gutterIcons
        set(value) { updateState { it.copy(gutterIcons = value) } }

    var inspection: Boolean
        get() = state.inspection
        set(value) { updateState { it.copy(inspection = value) } }

    var testSourceSets: Boolean
        get() = state.testSourceSets
        set(value) { updateState { it.copy(testSourceSets = value) } }

    companion object {
        fun getInstance(): ExpectActualSettings = service()
    }
}
