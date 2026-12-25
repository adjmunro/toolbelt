package nz.adjmunro.toolbelt.catalogs

import com.intellij.codeInsight.hints.declarative.EndOfLinePosition
import com.intellij.codeInsight.hints.declarative.HintFormat
import com.intellij.codeInsight.hints.declarative.InlayActionData
import com.intellij.codeInsight.hints.declarative.InlayActionHandler
import com.intellij.codeInsight.hints.declarative.InlayActionPayload
import com.intellij.codeInsight.hints.declarative.InlayHintsCollector
import com.intellij.codeInsight.hints.declarative.InlayHintsProvider
import com.intellij.codeInsight.hints.declarative.InlayTreeSink
import com.intellij.codeInsight.hints.declarative.OwnBypassCollector
import com.intellij.codeInsight.hints.declarative.StringInlayActionPayload
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.event.EditorMouseEvent
import com.intellij.openapi.project.DumbAware
import com.intellij.psi.PsiFile
import nz.adjmunro.toolbelt.catalogs.SyncedModel.of

/** At the end of a library's line in the catalogue: the version Gradle really used, if it isn't the declared one. */
internal class ResolvedHints : InlayHintsProvider, DumbAware {
    override fun createCollector(file: PsiFile, editor: Editor): InlayHintsCollector? {
        if (!CatalogsSettings.isOn { it.resolvedVersions } || CatalogFiles.asCatalog(file) == null) return null
        return object : OwnBypassCollector {
            override fun collectHintsForFile(file: PsiFile, sink: InlayTreeSink) {
                val toml = CatalogFiles.asCatalog(file) ?: return
                val resolutions = SyncedModel.resolutions(file.project, file.virtualFile ?: return)
                if (resolutions.isEmpty()) return
                for (library in Catalog.of(toml).libraries) {
                    val others = differing(library, resolutions.of(library.coordinate))
                    if (others.isNotEmpty()) show(library, others, editor, sink)
                }
            }
        }
    }

    private fun show(library: LibraryEntry, others: Set<Resolution>, editor: Editor, sink: InlayTreeSink) {
        val byVersion = others.groupBy({ it.version }, { it.module.path }).toSortedMap(Versions.ORDER.reversed())
        val declared = library.version?.let { "The catalogue declares $it." } ?: "The catalogue declares no version."
        val tooltip = byVersion.entries.joinToString(". ", postfix = ". $declared") { (version, modules) ->
            val shown = modules.sorted().take(MAX_MODULES).joinToString(", ")
            "Gradle resolved $version in $shown" + if (modules.size > MAX_MODULES) " and ${modules.size - MAX_MODULES} more" else ""
        }
        val line = editor.document.getLineNumber(library.key.textRange.startOffset)
        sink.addPresentation(EndOfLinePosition(line), tooltip = tooltip, hintFormat = HintFormat.default) {
            linkedText(
                "resolved ${byVersion.keys.joinToString(", ")}",
                InlayActionData(StringInlayActionPayload(library.alias), WhyThisVersionHandler.ID),
            )
        }
    }

    companion object {
        private const val MAX_MODULES = 5

        /** Resolutions that aren't what the catalogue asks for. All of them if it leaves the version open. */
        fun differing(library: LibraryEntry, resolutions: Set<Resolution>): Set<Resolution> {
            val declared = library.version?.exact ?: return resolutions
            return resolutions.filterTo(LinkedHashSet()) { it.version != declared }
        }
    }
}

/** Click on the hint. */
// Without this the compiler adds a bridge to the deprecated handleClick(Editor, ...), which the verifier reports.
@JvmDefaultWithoutCompatibility
internal class WhyThisVersionHandler : InlayActionHandler {
    override fun handleClick(e: EditorMouseEvent, payload: InlayActionPayload) {
        val editor = e.editor
        val alias = (payload as? StringInlayActionPayload)?.text ?: return
        WhyThisVersion.getInstance(editor.project ?: return).ask(editor, alias)
    }

    companion object {
        const val ID = "nz.adjmunro.toolbelt.catalogs.why"
    }
}
