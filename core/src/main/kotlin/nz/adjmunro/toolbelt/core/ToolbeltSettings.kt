package nz.adjmunro.toolbelt.core

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.SerializablePersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service
import com.intellij.util.xmlb.annotations.XCollection

/**
 * Which features are off. Only the off ones are stored, so a new feature starts on.
 * Features use [Feature] instead of calling this.
 */
@Service
@State(name = "Toolbelt", storages = [Storage("toolbelt.xml")])
class ToolbeltSettings : SerializablePersistentStateComponent<ToolbeltSettings.Data>(Data()) {
    data class Data(
        @JvmField
        @field:XCollection(propertyElementName = "disabled", elementName = "feature", valueAttributeName = "id")
        val disabled: Set<String> = emptySet(),
    )

    fun isEnabled(featureId: String): Boolean = featureId !in state.disabled

    fun setEnabled(featureId: String, enabled: Boolean) {
        if (isEnabled(featureId) == enabled) return
        updateState { Data(if (enabled) it.disabled - featureId else it.disabled + featureId) }
        ApplicationManager.getApplication().messageBus.syncPublisher(FeatureToggleListener.TOPIC)
            .featureToggled(featureId, enabled)
    }

    companion object {
        fun getInstance(): ToolbeltSettings = service()
    }
}
