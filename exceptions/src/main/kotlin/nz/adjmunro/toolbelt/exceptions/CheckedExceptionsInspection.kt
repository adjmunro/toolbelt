package nz.adjmunro.toolbelt.exceptions

import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.LocalInspectionToolSession
import com.intellij.codeInspection.LocalQuickFix
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.openapi.roots.TestSourcesFilter
import com.intellij.psi.PsiElementVisitor
import com.intellij.psi.PsiFile
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.psi.KtCodeFragment
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtVisitorVoid

/** Warns about checked exceptions that nothing catches or declares. */
class CheckedExceptionsInspection : LocalInspectionTool() {
    // An edit in a private function changes the warnings at its callers.
    override fun runForWholeFile(): Boolean = true

    override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean, session: LocalInspectionToolSession): PsiElementVisitor {
        val file = holder.file
        if (!ExceptionsFeature.isEnabled || file !is KtFile || !isChecked(file)) return PsiElementVisitor.EMPTY_VISITOR
        return object : KtVisitorVoid() {
            override fun visitFile(file: PsiFile) = analyze(file as KtFile) { report(file, holder) }
        }
    }

    private fun isChecked(file: KtFile): Boolean {
        if (file.isScript() || file is KtCodeFragment || file.isCompiled) return false
        val virtualFile = file.originalFile.virtualFile ?: return false
        return ExceptionsSettings.getInstance().checkTests || !TestSourcesFilter.isTestSources(virtualFile, file.project)
    }

    context(_: KaSession)
    private fun report(file: KtFile, holder: ProblemsHolder) {
        val project = file.project
        val filter = ExceptionFilter(
            ExceptionsSettings.getInstance().unchecked,
            IgnoreList(IgnoredExceptions.getInstance(project).patterns),
        )
        val unhandled = ExceptionFlow(file, filter, LambdaRules(project)).findUnhandled()
        // a.b++ reads and writes, so one name can throw twice.
        for ((anchor, sites) in unhandled.entries.groupBy({ it.key.anchor }, { it })) {
            val problems = sites.flatMap { it.value }.distinctBy { it.exception }
            val element = sites.first().key.element
            holder.registerProblem(anchor, message(problems), *fixes(element, problems).toTypedArray<LocalQuickFix>())
        }
    }

    private fun message(problems: List<Unhandled>): String = "Unhandled " + problems.joinToString { problem ->
        val origin = problem.origin
        problem.exception.shortName + when {
            origin == null -> ""
            origin.callee == null -> " thrown in ${origin.function}"
            else -> " from ${origin.callee} in ${origin.function}"
        }
    }
}
