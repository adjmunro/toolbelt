package nz.adjmunro.toolbelt.mismatch

import com.intellij.openapi.options.BoundSearchableConfigurable
import com.intellij.openapi.ui.DialogPanel
import com.intellij.ui.dsl.builder.bindIntText
import com.intellij.ui.dsl.builder.bindSelected
import com.intellij.ui.dsl.builder.panel

/** Settings, Tools, Toolbelt, Type Mismatch Hints. */
class MismatchConfigurable :
    BoundSearchableConfigurable("Type Mismatch Hints", "", "nz.adjmunro.toolbelt.settings.mismatch") {
    private val settings get() = MismatchSettings.getInstance()

    // Fields write here, and apply() stores the lot in one go, so files are highlighted again once.
    private var draft = settings.state

    override fun createPanel(): DialogPanel = panel {
        row {
            checkBox("Show hints when only the nullability differs")
                .bindSelected({ draft.nullability }, { draft = draft.copy(nullability = it) })
                .comment("Such as <code>needs non-null String</code>.")
        }
        row {
            checkBox("Name the type parameter that differs")
                .bindSelected({ draft.nameParameters }, { draft = draft.copy(nameParameters = it) })
                .comment("Such as <code>Result&lt;T: needs User got UserDto&gt;</code>. Collections never show names.")
        }
        row("Longest hint:") {
            intTextField(MismatchSettings.LENGTHS)
                .bindIntText({ draft.maxLength }, { draft = draft.copy(maxLength = it) })
            label("characters")
        }
        row { comment("Hover over a hint to see both types in full. Change the colours in Editor | Color Scheme | Type Mismatch Hints.") }
    }

    override fun reset() {
        draft = settings.state
        super.reset()
    }

    override fun apply() {
        super.apply()
        settings.update(draft)
    }
}
