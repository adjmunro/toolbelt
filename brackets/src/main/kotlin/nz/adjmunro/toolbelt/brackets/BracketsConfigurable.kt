package nz.adjmunro.toolbelt.brackets

import com.intellij.openapi.options.BoundSearchableConfigurable
import com.intellij.openapi.ui.DialogPanel
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.dsl.builder.Cell
import com.intellij.ui.dsl.builder.bindIntText
import com.intellij.ui.dsl.builder.bindSelected
import com.intellij.ui.dsl.builder.bindValue
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.dsl.builder.selected

/** Settings, Tools, Toolbelt, Brackets. */
class BracketsConfigurable : BoundSearchableConfigurable("Brackets", "", "nz.adjmunro.toolbelt.settings.brackets") {
    private val settings get() = BracketsSettings.getInstance()

    // Fields write here, and apply() stores the lot in one go, so editors refresh once.
    private var draft = settings.state

    override fun createPanel(): DialogPanel = panel {
        group("Colour by Nesting Depth") {
            row { checkBox("Round brackets ( )").bind({ round }) { copy(round = it) } }
            row { checkBox("Square brackets [ ]").bind({ square }) { copy(square = it) } }
            row { checkBox("Curly brackets { }").bind({ curly }) { copy(curly = it) } }
            row { checkBox("Angle brackets < >").bind({ angle }) { copy(angle = it) }.comment("Type arguments and type parameters only.") }
            row { checkBox("XML and HTML tags").bind({ tags }) { copy(tags = it) } }
            row { comment("Change the colours in Editor | Color Scheme | Toolbelt Brackets.") }
        }
        group("Indent Guides") {
            row {
                checkBox("Colour indent guides by depth").bind({ passiveGuides }) { copy(passiveGuides = it) }
            }
            row {
                checkBox("Highlight the guide of the caret's scope").bind({ activeGuide }) { copy(activeGuide = it) }
                    .comment("While either is on, these replace the IDE's own indent guides.")
            }
        }
        group("Restrained Mode") {
            lateinit var box: Cell<JBCheckBox>
            row {
                box = checkBox("Fade brackets outside the caret's scope")
                    .bind({ restrained }) { copy(restrained = it) }
            }
            indent {
                row("Opacity of faded brackets, %:") {
                    slider(0, 100, 5, 25).bindValue({ draft.fadedOpacity }, { draft = draft.copy(fadedOpacity = it) })
                }.enabledIf(box.selected)
            }
        }
        row("Skip files larger than:") {
            intTextField(1..BracketsSettings.MAX_FILE_SIZE_KB)
                .bindIntText({ draft.maxFileSizeKb }, { draft = draft.copy(maxFileSizeKb = it) })
            label("KB")
        }
    }

    override fun reset() {
        draft = settings.state
        super.reset()
    }

    override fun apply() {
        super.apply()
        settings.update(draft)
    }

    private fun Cell<JBCheckBox>.bind(
        get: BracketsSettings.Data.() -> Boolean,
        with: BracketsSettings.Data.(Boolean) -> BracketsSettings.Data,
    ): Cell<JBCheckBox> = bindSelected({ draft.get() }, { draft = draft.with(it) })
}
