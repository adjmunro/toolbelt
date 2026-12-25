package nz.adjmunro.toolbelt.diffbase

import com.intellij.openapi.options.BoundSearchableConfigurable
import com.intellij.openapi.ui.DialogPanel
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.dsl.builder.Cell
import com.intellij.ui.dsl.builder.bindIntText
import com.intellij.ui.dsl.builder.bindSelected
import com.intellij.ui.dsl.builder.panel

/** Settings, Tools, Toolbelt, Diff Base. */
class DiffBaseConfigurable : BoundSearchableConfigurable("Diff Base", "", "nz.adjmunro.toolbelt.settings.diffbase") {
    private val settings get() = DiffBaseSettings.getInstance()

    // Fields write here, and apply() stores the lot in one go, so editors refresh once.
    private var draft = settings.state

    override fun createPanel(): DialogPanel = panel {
        row { comment("Pick what to compare with from the Diff widget in the status bar.") }
        group("Editor") {
            row {
                checkBox("Show deleted and old lines in red above the new ones").bind({ ghostLines }) { copy(ghostLines = it) }
            }
            row { checkBox("Highlight the changed words within a line").bind({ wordHighlights }) { copy(wordHighlights = it) } }
            row { checkBox("Show marks on the scrollbar").bind({ scrollbarMarks }) { copy(scrollbarMarks = it) } }
            row("Skip files larger than:") {
                intTextField(1..DiffBaseSettings.MAX_FILE_SIZE_KB)
                    .bindIntText({ draft.maxFileSizeKb }, { draft = draft.copy(maxFileSizeKb = it) })
                label("KB")
            }
        }
        group("Project Tree") {
            row {
                checkBox("Colour changed files and their folders").bind({ treeColours }) { copy(treeColours = it) }
                    .comment("Replaces the IDE's own version control colours while a base is picked.")
            }
            row {
                checkBox("Show deleted files in red").bind({ ghostFiles }) { copy(ghostFiles = it) }
                    .comment("Double-click one to read the version in the base.")
            }
        }
        row { comment("Change the colours in Editor | Color Scheme | Toolbelt Diff Base.") }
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
        get: DiffBaseSettings.Data.() -> Boolean,
        with: DiffBaseSettings.Data.(Boolean) -> DiffBaseSettings.Data,
    ): Cell<JBCheckBox> = bindSelected({ draft.get() }, { draft = draft.with(it) })
}
