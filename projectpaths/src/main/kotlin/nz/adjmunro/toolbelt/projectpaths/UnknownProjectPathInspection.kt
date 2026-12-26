package nz.adjmunro.toolbelt.projectpaths

import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.ProblemHighlightType
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.modcommand.ModPsiUpdater
import com.intellij.modcommand.PsiUpdateModCommandQuickFix
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskType
import com.intellij.openapi.externalSystem.service.internal.ExternalSystemProcessingManager
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.io.FileUtil
import com.intellij.psi.ElementManipulators
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiElementVisitor
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.util.text.EditDistance
import nz.adjmunro.toolbelt.gradlemodel.script.CallKind
import nz.adjmunro.toolbelt.gradlemodel.script.PathLiteral
import nz.adjmunro.toolbelt.gradlemodel.script.childPath
import nz.adjmunro.toolbelt.gradlemodel.script.pathLiteral

/** Project paths that don't exist. Says nothing unless the synced model is there to say so. */
class UnknownProjectPathInspection : LocalInspectionTool() {
    override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean): PsiElementVisitor {
        val project = holder.project
        if (DumbService.isDumb(project) || isSyncing(project)) return PsiElementVisitor.EMPTY_VISITOR
        val context = scriptContext(holder.file)?.takeIf { it.canFlag } ?: return PsiElementVisitor.EMPTY_VISITOR

        // A script that asks `findProject(":a")` knows the project may be missing.
        val optional by lazy {
            PsiTreeUtil.collectElements(holder.file) { true }
                .mapNotNull { pathLiteral(it, context.isSettings) }
                .filter { it.kind == CallKind.LOOKUP }
                .mapNotNullTo(HashSet()) { it.absolutePath(context.currentProject) }
        }

        return object : PsiElementVisitor() {
            override fun visitElement(element: PsiElement) {
                val literal = pathLiteral(element, context.isSettings) ?: return
                when (literal.kind) {
                    CallKind.PROJECT -> if (literal.isCertain && literal.absolutePath(context.currentProject) !in optional) {
                        checkExists(holder, context, literal)
                    }
                    CallKind.INCLUDE -> checkDirectory(holder, context, literal)
                    CallKind.LOOKUP -> {}
                }
            }
        }
    }

    private fun checkExists(holder: ProblemsHolder, context: ScriptContext, literal: PathLiteral) {
        val path = literal.absolutePath(context.currentProject) ?: return
        if (context.find(path) != null || context.mayHaveUnread(path)) return

        var suggestion = closestPath(path, context.view.projects.keys - ":")
        // Keep a relative path relative where the suggestion allows it.
        val base = literal.base(context.currentProject)
        if (literal.isRelative && base != null) suggestion = suggestion?.removePrefix(childPath(base, ""))

        holder.registerProblem(
            literal.element,
            literal.contentRange,
            "Unknown Gradle project path '$path'",
            *listOfNotNull(suggestion?.let(::ReplacePathFix)).toTypedArray(),
        )
    }

    /** Gradle accepts an `include` of anything, so only point out a directory that isn't there. */
    private fun checkDirectory(holder: ProblemsHolder, context: ScriptContext, literal: PathLiteral) {
        if (!context.canCheckDirectories) return
        val path = literal.absolutePath(null) ?: return
        val overrides = context.view.settings?.projectDirs.orEmpty()
        if (path in overrides && overrides[path] == null) return
        val entry = context.view.projects[path] ?: return
        if (context.view.directoryOf(entry) != null) return

        holder.registerProblem(
            literal.element,
            "No directory for project '$path' at " +
                (FileUtil.getRelativePath(context.view.root.path, entry.dir, '/') ?: entry.dir),
            ProblemHighlightType.WEAK_WARNING,
            literal.contentRange,
        )
    }
}

private fun isSyncing(project: Project): Boolean =
    ExternalSystemProcessingManager.getInstance()
        .hasTaskOfTypeInProgress(ExternalSystemTaskType.RESOLVE_PROJECT, project)

private class ReplacePathFix(private val path: String) : PsiUpdateModCommandQuickFix() {
    override fun getFamilyName(): String = "Change to the closest project path"

    override fun getName(): String = "Change to '$path'"

    override fun applyFix(project: Project, element: PsiElement, updater: ModPsiUpdater) {
        ElementManipulators.handleContentChange(element, path)
    }
}

/** The existing path [unknown] was most likely meant to be, or null if none is near. */
internal fun closestPath(unknown: String, known: Collection<String>): String? {
    val allowed = when {
        unknown.length <= 2 -> 0
        unknown.length <= 4 -> 1
        unknown.length <= 10 -> 2
        else -> 3
    }
    known.map { it to EditDistance.optimalAlignment(unknown, it, false) }
        .filter { it.second <= allowed }
        .minByOrNull { it.second }
        ?.let { return it.first }

    // The right module under the wrong parent, or with the parent left out.
    val name = unknown.substringAfterLast(':')
    return known.singleOrNull { it.substringAfterLast(':').equals(name, ignoreCase = true) }
}
