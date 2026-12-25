package nz.adjmunro.toolbelt.bongocat

import com.intellij.openapi.components.SerializablePersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service
import com.intellij.util.xmlb.annotations.OptionTag

/** Size and opacity are percentages. Read on every paint, so a change shows at once. */
@Service
@State(name = "ToolbeltBongoCat", storages = [Storage("toolbelt.xml")])
internal class BongoCatSettings : SerializablePersistentStateComponent<BongoCatSettings.Data>(Data()) {
    // Without the annotation the serialiser skips final fields, and nothing would be saved.
    data class Data(
        @JvmField @field:OptionTag val size: Int = 100,
        @JvmField @field:OptionTag val opacity: Int = 100,
        @JvmField @field:OptionTag val bam: Boolean = true,
    )

    // The file can be edited by hand.
    val size: Int get() = state.size.coerceIn(SIZES)
    val opacity: Int get() = state.opacity.coerceIn(OPACITIES)

    fun change(update: (Data) -> Data) {
        updateState(update)
    }

    companion object {
        val SIZES = 50..200
        val OPACITIES = 10..100

        fun getInstance(): BongoCatSettings = service()
    }
}
