package dev.toolbelt.panel

import com.intellij.openapi.components.RoamingType
import com.intellij.openapi.components.SerializablePersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.util.xmlb.annotations.Attribute
import com.intellij.util.xmlb.annotations.OptionTag
import com.intellij.util.xmlb.annotations.Tag
import com.intellij.util.xmlb.annotations.XCollection
import java.awt.Rectangle

/** The project's panel. In the same file as the IDE's own layout, so both are always from the same save. */
@Service(Service.Level.PROJECT)
@State(name = "ToolbeltControlPanel", storages = [Storage(StoragePathMacros.PRODUCT_WORKSPACE_FILE)])
internal class PanelStore : SerializablePersistentStateComponent<PanelState>(PanelState()) {
    fun save(state: PanelState) {
        if (state != this.state) updateState { state }
    }

    companion object {
        fun getInstance(project: Project): PanelStore = project.service()
    }
}

/** The panel that was used last, in any project. A project that never had one starts from it. */
@Service
@State(name = "ToolbeltLastControlPanel", storages = [Storage("toolbelt-panel.xml", roamingType = RoamingType.DISABLED)])
internal class LastPanel : SerializablePersistentStateComponent<LastPanel.Data>(Data()) {
    data class Data(
        @JvmField @field:OptionTag val selected: Int = 0,
        @JvmField @field:XCollection(style = XCollection.Style.v2) val tabs: List<PanelTab> = emptyList(),
        @JvmField @field:OptionTag val bounds: Bounds? = null,
    )

    @Tag("bounds")
    data class Bounds(
        @JvmField @field:Attribute val x: Int = 0,
        @JvmField @field:Attribute val y: Int = 0,
        @JvmField @field:Attribute val width: Int = 0,
        @JvmField @field:Attribute val height: Int = 0,
    )

    val bounds: Rectangle? get() = state.bounds?.takeIf { it.width > 0 && it.height > 0 }?.run { Rectangle(x, y, width, height) }

    fun save(panel: PanelState, bounds: Rectangle?) {
        val data = Data(panel.selected, panel.tabs, bounds?.run { Bounds(x, y, width, height) } ?: state.bounds)
        if (data != state) updateState { data }
    }

    companion object {
        fun getInstance(): LastPanel = service()
    }
}
