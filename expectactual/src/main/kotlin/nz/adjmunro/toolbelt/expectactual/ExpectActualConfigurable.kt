package nz.adjmunro.toolbelt.expectactual

import com.intellij.openapi.options.BoundSearchableConfigurable
import com.intellij.openapi.ui.DialogPanel
import com.intellij.ui.dsl.builder.bindSelected
import com.intellij.ui.dsl.builder.panel

/** Settings, Tools, Toolbelt, Expect and Actual. */
class ExpectActualConfigurable : BoundSearchableConfigurable("Expect and Actual", "", "nz.adjmunro.toolbelt.settings.expectactual") {
    override fun createPanel(): DialogPanel = panel {
        val settings = ExpectActualSettings.getInstance()
        row {
            checkBox("Show coverage in the gutter")
                .bindSelected(settings::gutterIcons)
        }
        row {
            checkBox("Offer to create all missing actuals on an expect declaration")
                .bindSelected(settings::inspection)
                .comment("Adds a quick fix to the IDE's own error. Shows a warning only if the IDE's inspection is off.")
        }
        row {
            checkBox("Include test source sets")
                .bindSelected(settings::testSourceSets)
        }
    }

    override fun apply() {
        super.apply()
        ExpectActualRefresh.everywhere()
    }
}
