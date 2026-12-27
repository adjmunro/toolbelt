package nz.adjmunro.toolbelt.verticalmap

import com.intellij.openapi.application.ReadConstraint
import com.intellij.openapi.application.constrainedReadAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiWhiteSpace
import com.intellij.psi.SmartPointerManager
import com.intellij.psi.SmartPsiFileRange
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtPrimaryConstructor
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType

/** Where a map starts. It still finds the place after the file was edited. */
internal class Start private constructor(private val project: Project, val name: String?, private val caret: SmartPsiFileRange?, val code: CodePointer?) {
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
        /**
         * At the caret. If that is behind the end of something, as after a right-click beside a line, it is about what ends
         * there. Inside the brackets of a constructor it is about the class.
         */
        suspend fun at(project: Project, file: VirtualFile, offset: Int): Start? = committedReadAction(project) {
            val psi = file.takeIf { it.isValid }?.let(PsiManager.getInstance(project)::findFile) as? KtFile ?: return@committedReadAction null
            val isBehind = offset > 0 && psi.findElementAt(offset).let { it == null || it is PsiWhiteSpace } && psi.findElementAt(offset - 1).let { it != null && it !is PsiWhiteSpace }
            val at = if (isBehind) offset - 1 else offset.coerceAtMost(psi.textLength)
            val around = generateSequence(psi.findElementAt(at)) { it.parent }.filterIsInstance<KtNamedDeclaration>().filter { it !is KtParameter && it !is KtPrimaryConstructor }
            // A local variable isn't what the map is about.
            val declaration = around.firstOrNull { it.getStrictParentOfType<KtNamedDeclaration>().let { outer -> outer == null || outer is KtClassOrObject } }
            val pointers = SmartPointerManager.getInstance(project)
            Start(project, declaration?.name, pointers.createSmartPsiFileRangePointer(psi, TextRange(at, at)), declaration?.let(pointers::createSmartPsiElementPointer))
        }
    }
}

/** What is in the editors counts, and not what was there before the last keystroke. */
internal suspend fun <T> committedReadAction(project: Project, action: () -> T): T = constrainedReadAction(ReadConstraint.withDocumentsCommitted(project)) { action() }

/** The same for whatever needs an index or types. */
internal suspend fun <T> smartReadAction(project: Project, action: () -> T): T =
    constrainedReadAction(ReadConstraint.withDocumentsCommitted(project), ReadConstraint.inSmartMode(project)) { action() }
