package nz.adjmunro.toolbelt.verticalmap

import com.intellij.openapi.application.ReadConstraint
import com.intellij.openapi.application.constrainedReadAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiManager
import com.intellij.psi.SmartPointerManager
import com.intellij.psi.SmartPsiFileRange
import com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtParameter

/** Where a map starts. It still finds the place after the file was edited. */
internal class Start private constructor(private val project: Project, val name: String?, private val caret: SmartPsiFileRange?, private val code: CodePointer?) {
    constructor(project: Project, name: String, code: CodePointer) : this(project, name, null, code)

    /** Null if somebody has deleted the code. */
    suspend fun find(): Pair<VirtualFile, Int>? = committedReadAction(project) {
        val declaration = code?.element
        val offset = caret?.range?.startOffset
        when {
            code == null -> offset?.let { at -> caret.virtualFile?.takeIf { it.isValid }?.let { it to at } }
            declaration == null -> null
            // The caret says more than the declaration. A Koin module has many definitions in it.
            offset != null && offset in declaration.textRange.startOffset..declaration.textRange.endOffset -> declaration.containingFile.virtualFile to offset
            else -> declaration.containingFile.virtualFile to declaration.textOffset
        }
    }

    companion object {
        /** At the caret. */
        suspend fun at(project: Project, file: VirtualFile, offset: Int): Start? = committedReadAction(project) {
            val psi = file.takeIf { it.isValid }?.let(PsiManager.getInstance(project)::findFile) as? KtFile ?: return@committedReadAction null
            val at = offset.coerceAtMost(psi.textLength)
            val around = generateSequence(psi.findElementAt(at)) { it.parent }.filterIsInstance<KtNamedDeclaration>().filter { it !is KtParameter }.toList()
            val pointers = SmartPointerManager.getInstance(project)
            // A local variable isn't what the map is about.
            val declaration = around.firstOrNull { PsiTreeUtil.getParentOfType(it, KtNamedDeclaration::class.java)?.let { outer -> outer is org.jetbrains.kotlin.psi.KtClassOrObject } != false }
            Start(project, declaration?.name, pointers.createSmartPsiFileRangePointer(psi, TextRange(at, at)), declaration?.let(pointers::createSmartPsiElementPointer))
        }
    }
}

/** What is in the editors counts, and not what was there before the last keystroke. */
internal suspend fun <T> committedReadAction(project: Project, action: () -> T): T = constrainedReadAction(ReadConstraint.withDocumentsCommitted(project)) { action() }

/** The same for whatever needs an index or types. */
internal suspend fun <T> smartReadAction(project: Project, action: () -> T): T =
    constrainedReadAction(ReadConstraint.withDocumentsCommitted(project), ReadConstraint.inSmartMode(project)) { action() }
