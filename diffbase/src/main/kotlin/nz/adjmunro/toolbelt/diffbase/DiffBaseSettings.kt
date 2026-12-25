package nz.adjmunro.toolbelt.diffbase

import com.intellij.openapi.components.SerializablePersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service
import com.intellij.openapi.project.ProjectManager
import com.intellij.util.xmlb.annotations.OptionTag

@Service
@State(name = "ToolbeltDiffBase", storages = [Storage("toolbelt.xml")])
class DiffBaseSettings : SerializablePersistentStateComponent<DiffBaseSettings.Data>(Data()) {
    // Without the annotation the serialiser skips final fields, and nothing would be saved.
    data class Data(
        @JvmField @field:OptionTag val ghostLines: Boolean = true,
        @JvmField @field:OptionTag val wordHighlights: Boolean = true,
        @JvmField @field:OptionTag val scrollbarMarks: Boolean = true,
        @JvmField @field:OptionTag val treeColours: Boolean = true,
        @JvmField @field:OptionTag val ghostFiles: Boolean = true,
        @JvmField @field:OptionTag val maxFileSizeKb: Int = 1000,
    ) {
        fun fits(length: Int): Boolean = length <= maxFileSizeKb * 1024
    }

    /** Stores [data] and shows it in every open project. Call it on the EDT. */
    fun update(data: Data) {
        if (data == state) return
        updateState { data }
        for (project in ProjectManager.getInstance().openProjects) DiffBaseService.ifActive(project)?.settingsChanged()
    }

    companion object {
        const val MAX_FILE_SIZE_KB: Int = 10_000

        fun getInstance(): DiffBaseSettings = service()
    }
}
