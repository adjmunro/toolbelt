package nz.adjmunro.toolbelt.exceptions

import com.intellij.openapi.options.BoundSearchableConfigurable
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogPanel
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.bindItem
import com.intellij.ui.dsl.builder.bindSelected
import com.intellij.ui.dsl.builder.bindText
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.dsl.builder.rows
import com.intellij.ui.dsl.listCellRenderer.textListCellRenderer

/** Settings, Tools, Toolbelt, Checked exceptions. */
class ExceptionsConfigurable(private val project: Project) :
    BoundSearchableConfigurable("Checked Exceptions", "", "nz.adjmunro.toolbelt.settings.exceptions") {

    override fun createPanel(): DialogPanel = panel {
        val settings = ExceptionsSettings.getInstance()
        val ignored = IgnoredExceptions.getInstance(project)
        row("Report unchecked exceptions:") {
            comboBox(UncheckedMode.entries, textListCellRenderer("") { it.label })
                .bindItem({ settings.unchecked }, { settings.unchecked = it ?: UncheckedMode.NEVER })
                .comment("Unchecked means RuntimeException, Error and their subclasses.")
        }
        row {
            checkBox("Check test sources").bindSelected(settings::checkTests)
        }
        group("Ignored Exceptions in This Project") {
            row {
                textArea()
                    .rows(8)
                    .align(AlignX.FILL)
                    .bindText(
                        { ignored.patterns.joinToString("\n") },
                        { text -> ignored.patterns = text.lines().map(String::trim).filter(String::isNotEmpty).distinct() },
                    )
                    .comment(
                        "One per line. <code>java.io.IOException</code> covers its subclasses too, " +
                            "<code>java.sql.*</code> is one package, <code>java.sql.**</code> includes the packages below it.",
                    )
            }
        }
    }

    override fun apply() {
        super.apply()
        recheckOpenFiles()
    }
}
