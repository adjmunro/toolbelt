package nz.adjmunro.toolbelt.catalogs

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.SerializablePersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service
import com.intellij.util.xmlb.annotations.OptionTag

/** Where Cmd-click on a library goes. */
enum class BrowserTarget(val label: String) {
    MAVEN_CENTRAL("Maven Central"),
    MVN_REPOSITORY("MvnRepository"),
}

@Service
@State(name = "ToolbeltCatalogs", storages = [Storage("toolbelt.xml")])
class CatalogsSettings : SerializablePersistentStateComponent<CatalogsSettings.Data>(Data()) {
    /** The serialiser skips final fields that have no annotation, so an option without one is lost on restart. */
    data class Data(
        @JvmField @field:OptionTag val scriptHints: Boolean = true,
        @JvmField @field:OptionTag val dependencyFindings: Boolean = true,
        @JvmField @field:OptionTag val completion: Boolean = true,
        @JvmField @field:OptionTag val updates: Boolean = true,
        @JvmField @field:OptionTag val webLinks: Boolean = true,
        @JvmField @field:OptionTag val resolvedVersions: Boolean = true,
        @JvmField @field:OptionTag val copyDeclaration: Boolean = true,
        @JvmField @field:OptionTag val sorting: Boolean = true,
        @JvmField @field:OptionTag val network: Boolean = true,
        @JvmField @field:OptionTag val preReleases: Boolean = false,
        @JvmField @field:OptionTag val browserTarget: BrowserTarget = BrowserTarget.MAVEN_CENTRAL,
    )

    /** Changes the options and redraws open editors if anything really changed. */
    fun change(update: (Data) -> Data) {
        val before = state
        val after = updateState(update)
        if (before != after) settingsChanged()
    }

    companion object {
        fun getInstance(): CatalogsSettings = service()

        /** Whether the module and this part of it are on. */
        fun isOn(part: (Data) -> Boolean): Boolean {
            // Null while the IDE shuts down or the plugin unloads.
            ApplicationManager.getApplication() ?: return false
            return CatalogsFeature.isEnabled && part(getInstance().state)
        }
    }
}
