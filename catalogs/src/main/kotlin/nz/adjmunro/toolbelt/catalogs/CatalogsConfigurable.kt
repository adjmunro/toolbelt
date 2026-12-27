package nz.adjmunro.toolbelt.catalogs

import com.intellij.openapi.options.BoundSearchableConfigurable
import com.intellij.openapi.ui.DialogPanel
import com.intellij.ui.dsl.builder.bindItem
import com.intellij.ui.dsl.builder.bindSelected
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.dsl.builder.selected
import com.intellij.ui.dsl.listCellRenderer.textListCellRenderer

/** Settings, Tools, Toolbelt, Version Catalogues. */
class CatalogsConfigurable :
    BoundSearchableConfigurable("Version Catalogues", "", "nz.adjmunro.toolbelt.settings.catalogs") {

    private var draft = CatalogsSettings.Data()

    override fun createPanel(): DialogPanel {
        draft = CatalogsSettings.getInstance().state
        return panel {
            group("Build Scripts") {
                row {
                    checkBox("Show what each catalogue accessor points to")
                        .bindSelected({ draft.scriptHints }, { draft = draft.copy(scriptHints = it) })
                        .comment("Takes the place of the IDE's own hint in Kotlin scripts while it is on.")
                }
                row {
                    checkBox("Show what the Dependency Analysis plugin found")
                        .bindSelected({ draft.dependencyFindings }, { draft = draft.copy(dependencyFindings = it) })
                        .comment("For projects that use this Gradle plugin. Marks dependencies that are unused, missing or in the wrong configuration.")
                }
            }
            group("Catalogue File") {
                row {
                    checkBox("Complete coordinates, plugin IDs and versions")
                        .bindSelected({ draft.completion }, { draft = draft.copy(completion = it) })
                }
                row {
                    checkBox("Show resolved versions that differ from the declared ones")
                        .bindSelected({ draft.resolvedVersions }, { draft = draft.copy(resolvedVersions = it) })
                }
                row {
                    checkBox("Offer to copy the dependency declaration")
                        .bindSelected({ draft.copyDeclaration }, { draft = draft.copy(copyDeclaration = it) })
                }
                row {
                    checkBox("Offer to sort the entries")
                        .bindSelected({ draft.sorting }, { draft = draft.copy(sorting = it) })
                }
                row {
                    val links = checkBox("Open libraries with Cmd-click in")
                        .bindSelected({ draft.webLinks }, { draft = draft.copy(webLinks = it) })
                    comboBox(BrowserTarget.entries, textListCellRenderer { it?.label.orEmpty() })
                        .bindItem({ draft.browserTarget }, { draft = draft.copy(browserTarget = it!!) })
                        .enabledIf(links.selected)
                }
            }
            group("Newer Versions") {
                row {
                    checkBox("Mark versions that have a newer release")
                        .bindSelected({ draft.updates }, { draft = draft.copy(updates = it) })
                }
                row {
                    checkBox("Offer pre-releases for stable versions too")
                        .bindSelected({ draft.preReleases }, { draft = draft.copy(preReleases = it) })
                }
                row {
                    checkBox("Allow network access")
                        .bindSelected({ draft.network }, { draft = draft.copy(network = it) })
                        .comment(
                            "Reads version lists from the repositories the project declares, for catalogues open in an " +
                                "editor. Off means no requests at all.",
                        )
                }
            }
        }
    }

    override fun reset() {
        draft = CatalogsSettings.getInstance().state
        super.reset()
    }

    override fun apply() {
        super.apply()
        CatalogsSettings.getInstance().change { draft }
    }
}
