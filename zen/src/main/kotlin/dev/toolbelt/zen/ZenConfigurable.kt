package dev.toolbelt.zen

import com.intellij.openapi.options.BoundSearchableConfigurable
import com.intellij.openapi.ui.DialogPanel
import com.intellij.ui.components.JBRadioButton
import com.intellij.ui.dsl.builder.Cell
import com.intellij.ui.dsl.builder.bind
import com.intellij.ui.dsl.builder.bindSelected
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.dsl.builder.selected

/** Settings, Tools, Toolbelt, Zen Mode. */
internal class ZenConfigurable : BoundSearchableConfigurable("Zen Mode", "", "dev.toolbelt.settings.zen") {
    private val settings get() = ZenSettings.getInstance()

    override fun createPanel(): DialogPanel = panel {
        lateinit var capsLock: Cell<JBRadioButton>
        buttonsGroup("Show the hidden tool windows with:") {
            row {
                capsLock = radioButton("Caps lock", RevealKey.CAPS_LOCK)
                    .comment("On shows them, off hides them.")
            }
            row {
                radioButton("Double Esc", RevealKey.DOUBLE_ESCAPE)
                    .comment("Each one shows or hides them. An Esc that closes a popup doesn't count.")
            }
            row {
                radioButton("Neither", RevealKey.NONE)
                    .comment("\"Show or Hide Tool Windows in Zen Mode\" can have a shortcut of its own in Keymap.")
            }
        }.bind({ settings.state.revealKey }, { key -> settings.change { it.copy(revealKey = key) } })
        row {
            checkBox("Keep letters lower case while caps lock is on")
                .bindSelected({ settings.state.keepLowerCase }, { on -> settings.change { it.copy(keepLowerCase = on) } })
                .comment("So you can type in a tool window that caps lock is showing. ⇧ still gives capitals.")
                .enabledIf(capsLock.selected)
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
