package nz.adjmunro.toolbelt.brackets

import com.intellij.openapi.components.SerializablePersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Document
import com.intellij.util.xmlb.annotations.OptionTag

@Service
@State(name = "ToolbeltBrackets", storages = [Storage("toolbelt.xml")])
class BracketsSettings : SerializablePersistentStateComponent<BracketsSettings.Data>(Data()) {
    // Without the annotation the serialiser skips final fields, and nothing would be saved.
    data class Data(
        @JvmField @field:OptionTag val round: Boolean = true,
        @JvmField @field:OptionTag val square: Boolean = true,
        @JvmField @field:OptionTag val curly: Boolean = true,
        @JvmField @field:OptionTag val angle: Boolean = true,
        @JvmField @field:OptionTag val tags: Boolean = true,
        @JvmField @field:OptionTag val passiveGuides: Boolean = true,
        @JvmField @field:OptionTag val activeGuide: Boolean = true,
        @JvmField @field:OptionTag val restrained: Boolean = false,
        /** How visible a bracket outside the caret's scope stays, in percent. */
        @JvmField @field:OptionTag val fadedOpacity: Int = 30,
        @JvmField @field:OptionTag val maxFileSizeKb: Int = 1000,
    ) {
        val guides: Boolean get() = passiveGuides || activeGuide

        fun fits(document: Document): Boolean = document.textLength <= maxFileSizeKb * 1024

        fun colours(kind: BracketKind): Boolean = when (kind) {
            BracketKind.ROUND -> round
            BracketKind.SQUARE -> square
            BracketKind.CURLY -> curly
            BracketKind.ANGLE -> angle
            BracketKind.TAG -> tags
        }
    }

    /** Stores [data] and shows it in every open editor. Call it on the EDT. */
    fun update(data: Data) {
        if (data == state) return
        updateState { data }
        BracketsService.refreshAll()
    }

    companion object {
        const val MAX_FILE_SIZE_KB: Int = 10_000

        fun getInstance(): BracketsSettings = service()
    }
}
