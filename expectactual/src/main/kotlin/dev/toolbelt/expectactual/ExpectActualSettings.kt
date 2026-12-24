package dev.toolbelt.expectactual

import com.intellij.openapi.components.SerializablePersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service

@Service
@State(name = "ToolbeltExpectActual", storages = [Storage("toolbelt.xml")])
class ExpectActualSettings : SerializablePersistentStateComponent<ExpectActualSettings.Data>(Data()) {
    data class Data(
        @JvmField val gutterIcons: Boolean = true,
        @JvmField val inspection: Boolean = true,
        @JvmField val testSourceSets: Boolean = true,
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
