package nz.adjmunro.toolbelt.expectactual

import com.intellij.openapi.project.Project
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.SmartPsiElementPointer
import com.intellij.psi.createSmartPointer
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtConstructor
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject

enum class CellState { PRESENT, INCOMPLETE, MISSING, OPTIONAL }

data class RowCell(
    val state: CellState,
    /** Where the actual is, or for a missing member the class it belongs in. */
    val actual: SmartPsiElementPointer<KtDeclaration>? = null,
    val sourceSet: String? = null,
    val missingMembers: List<String> = emptyList(),
)

enum class ExpectKind { FUNCTION, PROPERTY, CLASS }

/** One line of the tool window. Holds plain data, so painting and filtering never touch PSI. */
data class ExpectRow(
    val declaration: SmartPsiElementPointer<KtDeclaration>,
    val file: VirtualFile,
    val fqName: String,
    val label: String,
    val signature: String,
    /** The class a member belongs to. Null for a top-level declaration. */
    val owner: String?,
    val kind: ExpectKind,
    /** Relative to the project. */
    val path: String,
    /** From 1. */
    val line: Int,
    val gradleProject: String,
    val sourceSet: String,
    /** By column name. A column that is not here does not concern this declaration. */
    val cells: Map<String, RowCell>,
) {
    val missingTargets: List<String> get() = cells.filterValues { it.state == CellState.MISSING }.keys.sorted()
    val isMissing: Boolean get() = cells.values.any { it.state == CellState.MISSING }
}

/** Needs a read action in smart mode, off the EDT. */
internal fun rowsOf(file: KtFile): List<ExpectRow> = coverageOf(file).flatMap { coverage ->
    listOf(rowOf(file, coverage.declaration, coverage, coverage.cells.mapKeys { it.key.targetName }.mapValues { cellOf(it.value) })) +
        memberRows(file, coverage)
}

/** A member gets a row only when an actual class lacks it. If the whole class is missing, the class's own row says so. */
private fun memberRows(file: KtFile, coverage: Coverage): List<ExpectRow> {
    val incomplete = coverage.cells.values.filterIsInstance<Cell.Incomplete>()
    val members = incomplete.flatMapTo(LinkedHashSet()) { it.members }
    return members.map { member ->
        val cells = coverage.cells.entries.associate { (target, cell) ->
            target.targetName to when {
                cell is Cell.Incomplete && member in cell.members -> RowCell(CellState.MISSING, cell.actual, cell.sourceSet)
                cell is Cell.Incomplete -> RowCell(CellState.PRESENT, cell.actual, cell.sourceSet)
                // The class's row already reports this target, so the member's row leaves it blank.
                cell == Cell.Missing -> null
                else -> cellOf(cell)
            }
        }.mapNotNull { (target, cell) -> cell?.let { target to it } }.toMap()
        rowOf(file, member, coverage, cells)
    }
}

private fun cellOf(cell: Cell): RowCell = when (cell) {
    is Cell.Present -> RowCell(CellState.PRESENT, cell.actual, cell.sourceSet)
    is Cell.Incomplete -> RowCell(CellState.INCOMPLETE, cell.actual, cell.sourceSet, cell.members.map(::labelOf))
    Cell.Missing -> RowCell(CellState.MISSING)
    Cell.Optional -> RowCell(CellState.OPTIONAL)
}

private fun rowOf(file: KtFile, declaration: KtDeclaration, coverage: Coverage, cells: Map<String, RowCell>): ExpectRow {
    val project = file.project
    val virtualFile = file.originalFile.virtualFile
    val owners = generateSequence(declaration.containingClassOrObject) { it.containingClassOrObject }.toList().asReversed()
    val owner = owners.joinToString(".") { it.name.orEmpty() }.ifEmpty { null }
    val document = PsiDocumentManager.getInstance(project).getDocument(file)
    val start = (declaration as? KtNamedDeclaration)?.nameIdentifier ?: declaration
    return ExpectRow(
        declaration = declaration.createSmartPointer(),
        file = virtualFile,
        fqName = coverage.declaration.fqName?.asString().orEmpty(),
        label = listOfNotNull(owner, labelOf(declaration)).joinToString("."),
        signature = signatureOf(declaration),
        owner = owner,
        kind = when (declaration) {
            is KtClassOrObject -> ExpectKind.CLASS
            is KtNamedFunction, is KtConstructor<*> -> ExpectKind.FUNCTION
            else -> ExpectKind.PROPERTY
        },
        path = relativePath(project, virtualFile),
        line = (document?.getLineNumber(start.textRange.startOffset) ?: 0) + 1,
        gradleProject = coverage.sourceSet.gradleProject,
        sourceSet = coverage.sourceSet.name,
        cells = cells,
    )
}

private fun relativePath(project: Project, file: VirtualFile): String {
    val root = project.guessProjectDir()
    return root?.let { VfsUtilCore.getRelativePath(file, it) }
        ?: project.basePath?.let { base -> file.path.takeIf { it.startsWith("$base/") }?.removePrefix("$base/") }
        ?: file.path.removePrefix("/")
}
