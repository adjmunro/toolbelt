package nz.adjmunro.toolbelt.projectpaths

import com.intellij.openapi.project.Project
import com.intellij.psi.PsiFileSystemItem
import com.intellij.psi.PsiManager
import nz.adjmunro.toolbelt.gradlemodel.BuildView
import nz.adjmunro.toolbelt.gradlemodel.PathLiteral
import nz.adjmunro.toolbelt.gradlemodel.ProjectEntry

/** The build file of a project, its directory if it has none, or null if that doesn't exist either. */
internal fun navigationTarget(project: Project, view: BuildView, entry: ProjectEntry): PsiFileSystemItem? {
    val dir = view.directoryOf(entry)?.takeIf { it.isDirectory } ?: return null
    val manager = PsiManager.getInstance(project)
    return view.buildScriptOf(entry)?.let(manager::findFile) ?: manager.findDirectory(dir)
}

/** What a literal points at, if it names a project that exists on disk. */
internal fun navigationTarget(context: ScriptContext, literal: PathLiteral): Pair<String, PsiFileSystemItem>? {
    val path = literal.absolutePath(context.currentProject) ?: return null
    val entry = context.find(path) ?: return null
    val target = navigationTarget(literal.element.project, context.view, entry) ?: return null
    return path to target
}
