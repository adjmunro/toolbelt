package nz.adjmunro.toolbelt.expectactual

import com.intellij.codeInsight.daemon.LineMarkerInfo
import com.intellij.codeInsight.daemon.LineMarkerProviderDescriptor
import com.intellij.openapi.editor.markup.GutterIconRenderer
import com.intellij.openapi.util.text.StringUtil
import com.intellij.psi.PsiElement
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import javax.swing.Icon

/** How many targets have an actual. A click opens the tool window, since the IDE's own icon already goes to the actuals. */
class CoverageLineMarkerProvider : LineMarkerProviderDescriptor() {
    override fun getName(): String = "Expect and actual coverage"

    override fun getIcon(): Icon = CoverageIcon(2, 3)

    override fun getLineMarkerInfo(element: PsiElement): LineMarkerInfo<*>? = null

    override fun collectSlowLineMarkers(elements: List<PsiElement>, result: MutableCollection<in LineMarkerInfo<*>>) {
        if (!ExpectActualFeature.isEnabled || !ExpectActualSettings.getInstance().gutterIcons) return
        val file = elements.firstOrNull()?.containingFile as? KtFile ?: return
        if (SourceSetGraph.get(file.project).isEmpty) return
        // Cheap for a file that has no expects, and shared with the inspection for one that does.
        val coverages = coverageOf(file).filter { isIncluded(it.sourceSet) && it.cells.isNotEmpty() }
        if (coverages.isEmpty()) return

        val anchors = elements.toHashSet()
        for (coverage in coverages) {
            coverage.declaration.nameIdentifier?.takeIf { it in anchors }?.let { result += marker(it, coverage) }
            val incomplete = coverage.cells.filterValues { it is Cell.Incomplete }.mapValues { it.value as Cell.Incomplete }
            for (member in incomplete.values.flatMapTo(LinkedHashSet<KtDeclaration>()) { it.members }) {
                val anchor = ((member as? KtNamedDeclaration)?.nameIdentifier)?.takeIf { it in anchors } ?: continue
                val missing = incomplete.filterValues { member in it.members }.keys.map { it.targetName }
                val total = coverage.cells.size - coverage.missing.size
                result += marker(anchor, total - missing.size, total, listOf("Missing: ${missing.sorted().joinToString(", ")}"))
            }
        }
    }

    private fun marker(anchor: PsiElement, coverage: Coverage): LineMarkerInfo<PsiElement> {
        // An optional expectation needs no actual, so the targets without one don't count against it.
        val cells = coverage.cells.filterValues { it != Cell.Optional }
        val missing = coverage.missing.map { it.targetName }.sorted()
        val details = buildList {
            if (missing.isNotEmpty()) add("Missing: ${missing.joinToString(", ")}")
            for ((target, cell) in cells) {
                if (cell is Cell.Incomplete) add("${target.targetName} lacks ${cell.members.joinToString(", ", transform = ::labelOf)}")
            }
        }
        return marker(anchor, cells.values.count { it is Cell.Present }, cells.size, details)
    }

    private fun marker(anchor: PsiElement, covered: Int, total: Int, details: List<String>): LineMarkerInfo<PsiElement> {
        val title = when {
            total == 0 -> "Optional, no actual needed"
            covered == total && total == 1 -> "Has its actual"
            covered == total -> "Actuals for all $total targets"
            else -> "Actuals for $covered of $total targets"
        }
        val tooltip = (listOf(title) + details).joinToString("<br>") { StringUtil.escapeXmlEntities(it) }
        return LineMarkerInfo(
            anchor,
            anchor.textRange,
            CoverageIcon(covered, total),
            { "<html>$tooltip</html>" },
            { _, element -> ExpectActualToolWindow.show(element.project, element.text) },
            GutterIconRenderer.Alignment.RIGHT,
            { title },
        )
    }
}
