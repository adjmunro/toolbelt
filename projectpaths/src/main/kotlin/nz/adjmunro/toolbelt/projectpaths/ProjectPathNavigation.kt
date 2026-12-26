package nz.adjmunro.toolbelt.projectpaths

import com.intellij.codeInsight.daemon.RelatedItemLineMarkerInfo
import com.intellij.codeInsight.daemon.RelatedItemLineMarkerProvider
import com.intellij.codeInsight.navigation.NavigationGutterIconBuilder
import com.intellij.codeInsight.navigation.actions.GotoDeclarationHandler
import com.intellij.icons.AllIcons
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.markup.GutterIconRenderer
import com.intellij.openapi.project.DumbAware
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiElement
import nz.adjmunro.toolbelt.gradlemodel.script.pathLiteral
import nz.adjmunro.toolbelt.gradlemodel.script.pathLiteralAround
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.literals.GrLiteral
import javax.swing.Icon

/**
 * Cmd-click on a project path. These handlers run before symbol references, so the Groovy plugin's
 * own reference on `project(':a')` does not add a second target.
 */
class ProjectPathGotoDeclarationHandler : GotoDeclarationHandler, DumbAware {
    override fun getGotoDeclarationTargets(sourceElement: PsiElement?, offset: Int, editor: Editor): Array<PsiElement>? {
        val file = sourceElement?.containingFile ?: return null
        val literal = pathLiteralAround(sourceElement, isSettingsScript(file.name)) ?: return null
        val context = scriptContext(file) ?: return null
        val (_, target) = navigationTarget(context, literal) ?: return null
        return arrayOf(target)
    }
}

class ProjectPathLineMarkerProvider : RelatedItemLineMarkerProvider(), DumbAware {
    override fun getName(): String = "Gradle project path"

    override fun getIcon(): Icon = AllIcons.Nodes.Module

    override fun collectNavigationMarkers(
        element: PsiElement,
        result: MutableCollection<in RelatedItemLineMarkerInfo<*>>,
    ) {
        // Markers belong on leaves, so take the first one of each string: its opening quote.
        if (element.firstChild != null || element.prevSibling != null) return
        val string = element.parent
        if (string !is KtStringTemplateExpression && string !is GrLiteral) return
        val file = element.containingFile
        val literal = pathLiteral(string, isSettingsScript(file.name)) ?: return
        val context = scriptContext(file) ?: return
        val (path, target) = navigationTarget(context, literal) ?: return
        val what = if (target is PsiDirectory) "directory" else "build file"
        result.add(
            NavigationGutterIconBuilder.create(AllIcons.Nodes.Module)
                .setTarget(target)
                .setTooltipText("Open the $what of $path")
                .setAlignment(GutterIconRenderer.Alignment.LEFT)
                .createLineMarkerInfo(element),
        )
    }
}
