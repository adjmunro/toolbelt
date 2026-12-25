package nz.adjmunro.toolbelt.zen

import com.intellij.openapi.options.BoundSearchableConfigurable
import com.intellij.openapi.ui.DialogPanel
import com.intellij.ui.dsl.builder.bindSelected
import com.intellij.ui.dsl.builder.panel

/** Settings, Tools, Toolbelt, Zen Mode. */
internal class ZenConfigurable : BoundSearchableConfigurable("Zen Mode", "", "nz.adjmunro.toolbelt.settings.zen") {
    private val settings get() = ZenSettings.getInstance()

    override fun createPanel(): DialogPanel = panel {
        row {
            checkBox("Double Esc shows the hidden tool windows, and hides them again")
                .bindSelected({ settings.state.doubleEscape }, { on -> settings.change { it.copy(doubleEscape = on) } })
                .comment("For another shortcut, look for \"Show or Hide Tool Windows in Zen Mode\" in Keymap.")
        }
        row {
            checkBox("Show the toolbar, navigation bar and status bar with the tool windows")
                .bindSelected({ settings.state.revealBars }, { on -> settings.change { it.copy(revealBars = on) } })
        }
        row {
            checkBox("Hide editor tabs in zen mode")
                .bindSelected({ settings.state.hideTabs }, { on -> settings.change { it.copy(hideTabs = on) } })
        }
    }
}
