package nz.adjmunro.toolbelt.blame

import com.intellij.openapi.options.BoundSearchableConfigurable
import com.intellij.openapi.ui.DialogPanel
import com.intellij.ui.dsl.builder.Cell
import com.intellij.ui.dsl.builder.RightGap
import com.intellij.ui.dsl.builder.bindIntText
import com.intellij.ui.dsl.builder.bindSelected
import com.intellij.ui.dsl.builder.panel
import javax.swing.JCheckBox

/** Settings, Tools, Toolbelt, Git Blame. */
class BlameConfigurable : BoundSearchableConfigurable("Git Blame", "", "nz.adjmunro.toolbelt.settings.blame") {
    private val settings get() = BlameSettings.getInstance()

    override fun createPanel(): DialogPanel = panel {
        group("Where to Show It") {
            row {
                checkBox("At the end of the caret's line")
                    .bind({ it.inline }, { data, on -> data.copy(inline = on) })
                    .comment("Its colour is in Editor | Color Scheme | Git Blame.")
            }
            row {
                checkBox("In the status bar")
                    .bindSelected({ StatusBarSwitch.isOn }, { StatusBarSwitch.isOn = it })
                    .comment("The same switch as Git Blame in the status bar's own menu.")
            }
        }
        group("What to Show") {
            row { checkBox("Author").bind({ it.showAuthor }, { data, on -> data.copy(showAuthor = on) }) }
            row { checkBox("Date").bind({ it.showDate }, { data, on -> data.copy(showDate = on) }) }
            row {
                checkBox("First line of the commit message")
                    .bind({ it.showMessage }, { data, on -> data.copy(showMessage = on) })
            }
            row("Longest message:") {
                intTextField(BlameSettings.MESSAGE_LENGTHS)
                    .bindIntText({ settings.state.maxMessageLength }, { length -> settings.change { it.copy(maxMessageLength = length) } })
                    .gap(RightGap.SMALL)
                label("characters")
            }
        }
        buttonsGroup("Dates") {
            row {
                radioButton("Relative, such as 3 weeks ago")
                    .bindSelected({ settings.state.relativeDates }, { on -> settings.change { it.copy(relativeDates = on) } })
            }
            row {
                radioButton("Absolute, in the format set in Appearance & Behavior | System Settings | Date Formats")
                    .bindSelected({ !settings.state.relativeDates }, { on -> settings.change { it.copy(relativeDates = !on) } })
            }
            row { comment("Hold ⌥ (Alt) to see the other style.") }
        }
    }

    private fun Cell<JCheckBox>.bind(
        get: (BlameSettings.Data) -> Boolean,
        set: (BlameSettings.Data, Boolean) -> BlameSettings.Data,
    ): Cell<JCheckBox> = bindSelected({ get(settings.state) }, { on -> settings.change { set(it, on) } })
}
