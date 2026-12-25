package nz.adjmunro.toolbelt.expectactual

import com.intellij.codeInsight.daemon.HighlightDisplayKey
import com.intellij.codeInsight.intention.preview.IntentionPreviewInfo
import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.LocalInspectionToolSession
import com.intellij.codeInspection.LocalQuickFix
import com.intellij.codeInspection.ProblemDescriptor
import com.intellij.codeInspection.ProblemHighlightType
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.openapi.application.smartReadAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.guessProjectDir
import com.intellij.platform.ide.progress.runWithModalProgressBlocking
import com.intellij.profile.codeInspection.InspectionProjectProfileManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiElementVisitor
import com.intellij.psi.PsiFile
import com.intellij.psi.codeStyle.CodeStyleManager
import com.intellij.psi.createSmartPointer
import com.intellij.psi.util.parentOfType
import org.jetbrains.kotlin.idea.KotlinFileType
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtPsiFactory

/**
 * Offers to create every missing actual at once.
 *
 * The Kotlin plugin's own inspection, KotlinNoActualForExpect, already puts an error on the same `expect`
 * keyword. While it is on, this one adds its fix without a highlight. It warns only when that one is off.
 */
class MissingActualInspection : LocalInspectionTool() {
    override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean, session: LocalInspectionToolSession): PsiElementVisitor {
        val file = holder.file as? KtFile ?: return PsiElementVisitor.EMPTY_VISITOR
        if (!ExpectActualFeature.isEnabled || !ExpectActualSettings.getInstance().inspection) return PsiElementVisitor.EMPTY_VISITOR
        if (SourceSetGraph.get(file.project).isEmpty) return PsiElementVisitor.EMPTY_VISITOR
        val reportedByIde = isReportedByIde(file)
        // A problem without a highlight is no use in a batch report.
        if (reportedByIde && !isOnTheFly) return PsiElementVisitor.EMPTY_VISITOR

        return object : PsiElementVisitor() {
            override fun visitFile(file: PsiFile) {
                if (file is KtFile) check(file, holder, reportedByIde)
            }
        }
    }

    private fun check(file: KtFile, holder: ProblemsHolder, reportedByIde: Boolean) {
        val placement = ActualPlacement(file.project)
        for (coverage in coverageOf(file)) {
            if (!isIncluded(coverage.sourceSet) || coverage.missing.isEmpty()) continue
            val keyword = coverage.declaration.modifierList?.getModifier(KtTokens.EXPECT_KEYWORD) ?: continue
            val sourceSets = placement.sourceSetsFor(coverage).map { it.name }
            val fixes = if (sourceSets.isEmpty()) emptyArray() else arrayOf<LocalQuickFix>(CreateMissingActualsFix(sourceSets))
            val message = "No actual for ${coverage.missing.joinToString(", ") { it.targetName }}"
            if (reportedByIde) {
                // The editor drops anything milder that an error covers, fixes included, so reach on to the name.
                val end = coverage.declaration.nameIdentifier ?: keyword
                val range = keyword.textRange.union(end.textRange).shiftLeft(coverage.declaration.textRange.startOffset)
                holder.registerProblem(coverage.declaration, message, ProblemHighlightType.INFORMATION, range, *fixes)
            } else {
                holder.registerProblem(keyword, message, ProblemHighlightType.GENERIC_ERROR_OR_WARNING, *fixes)
            }
        }
    }

    private fun isReportedByIde(file: PsiFile): Boolean {
        val key = HighlightDisplayKey.find("KotlinNoActualForExpect") ?: return false
        return InspectionProjectProfileManager.getInstance(file.project).currentProfile.isToolEnabled(key, file)
    }
}

private class CreateMissingActualsFix(private val sourceSets: List<String>) : LocalQuickFix {
    override fun getFamilyName(): String = "Create all missing actuals"

    override fun getName(): String = "Create all missing actuals in ${sourceSets.joinToString(", ")}"

    // The stubs need resolve, which can't run on the EDT.
    override fun startInWriteAction(): Boolean = false

    override fun availableInBatchMode(): Boolean = false

    override fun applyFix(project: Project, descriptor: ProblemDescriptor) {
        val expect = expectOf(descriptor.psiElement)?.createSmartPointer() ?: return
        val creator = ActualCreator(project)
        val plans = runWithModalProgressBlocking(project, "Creating missing actuals") {
            smartReadAction(project) { expect.element?.let { creator.plan(listOf(it)) }.orEmpty() }
        }
        creator.create(plans)
    }

    override fun generatePreview(project: Project, previewDescriptor: ProblemDescriptor): IntentionPreviewInfo {
        // The preview works on a copy of the file, which has no source set.
        val copy = expectOf(previewDescriptor.psiElement) ?: return IntentionPreviewInfo.EMPTY
        val original = copy.containingFile.originalFile.findElementAt(copy.textOffset)?.let(::expectOf) ?: return IntentionPreviewInfo.EMPTY
        val plans = ActualCreator(project).plan(listOf(original))
        val first = plans.firstOrNull() ?: return IntentionPreviewInfo.EMPTY
        // The stub is only indented once it is in a file.
        val formatted = KtPsiFactory(project).createFile(first.stub.text)
        CodeStyleManager.getInstance(project).reformat(formatted)
        return IntentionPreviewInfo.CustomDiff(KotlinFileType.INSTANCE, pathOf(project, first.file), "", formatted.text, true)
    }

    /** The path and not only the name, because the folder may be new. */
    private fun pathOf(project: Project, file: ActualFile): String {
        val base = project.guessProjectDir()?.path?.trimEnd('/').orEmpty()
        return "${file.folder}/${file.name}".removePrefix("$base/")
    }

    private fun expectOf(element: PsiElement?): KtNamedDeclaration? =
        generateSequence(element?.parentOfType<KtNamedDeclaration>(withSelf = true)) { it.parentOfType<KtNamedDeclaration>() }
            .firstOrNull { it.isExpect() }
}
