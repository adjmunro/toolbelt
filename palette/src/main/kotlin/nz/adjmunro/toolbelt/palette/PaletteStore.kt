package nz.adjmunro.toolbelt.palette

import com.intellij.openapi.components.RoamingType
import com.intellij.openapi.components.SerializablePersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.util.xmlb.annotations.XCollection

/** The project's palettes. In the same file as the IDE's own layout, so both are always from the same save. */
@Service(Service.Level.PROJECT)
@State(name = "ToolbeltPalettes", storages = [Storage(StoragePathMacros.PRODUCT_WORKSPACE_FILE)])
internal class PaletteStore : SerializablePersistentStateComponent<PaletteState>(PaletteState()) {
    fun save(state: PaletteState) {
        if (state != this.state) updateState { state }
    }

    companion object {
        fun getInstance(project: Project): PaletteStore = project.service()
    }
}

/** The palettes that were open last, in any project. A project that never had one starts from them. */
@Service
@State(name = "ToolbeltLastPalettes", storages = [Storage("toolbelt-palettes.xml", roamingType = RoamingType.DISABLED)])
internal class LastPalettes : SerializablePersistentStateComponent<LastPalettes.Data>(Data()) {
    data class Data(@JvmField @field:XCollection(style = XCollection.Style.v2) val palettes: List<Palette> = emptyList())

    fun save(palettes: List<Palette>) {
        if (palettes != state.palettes) updateState { Data(palettes) }
    }

    companion object {
        fun getInstance(): LastPalettes = service()
    }
}
