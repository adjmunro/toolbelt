package nz.adjmunro.toolbelt.core

import com.intellij.openapi.options.BoundSearchableConfigurable
import com.intellij.openapi.ui.DialogPanel
import com.intellij.ui.dsl.builder.bindSelected
import com.intellij.ui.dsl.builder.panel

/** Settings, Tools, Toolbelt. One checkbox per `<feature>` entry. */
class ToolbeltConfigurable : BoundSearchableConfigurable("Toolbelt", "", "nz.adjmunro.toolbelt.settings") {
    override fun createPanel(): DialogPanel = panel {
        val settings = ToolbeltSettings.getInstance()
        for (feature in FeatureBean.EP_NAME.extensionList.sortedBy { it.displayName }) {
            row {
                val box = checkBox(feature.displayName)
                    .bindSelected({ settings.isEnabled(feature.id) }, { settings.setEnabled(feature.id, it) })
                if (feature.description.isNotEmpty()) box.comment(feature.description)
            }
        }
    }
}
