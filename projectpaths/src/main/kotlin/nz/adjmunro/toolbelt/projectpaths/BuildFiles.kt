package nz.adjmunro.toolbelt.projectpaths

import com.intellij.openapi.project.Project
import com.intellij.psi.PsiFileSystemItem
import com.intellij.psi.PsiManager

/** The build file of a project, its directory if it has none, or null if that doesn't exist either. */
internal fun navigationTarget(project: Project, view: BuildView, entry: ProjectEntry): PsiFileSystemItem? {
    val dir = view.directoryOf(entry)?.takeIf { it.isDirectory } ?: return null
    // The last two follow the usual `buildFileName = "${name}.gradle.kts"` convention, which the
    // settings script computes and so can't be read from it.
    val names = listOfNotNull(
        entry.buildFileName,
        "build.gradle.kts",
        "build.gradle",
        "${dir.name}.gradle.kts",
        "${dir.name}.gradle",
    )
    val manager = PsiManager.getInstance(project)
    val file = names.firstNotNullOfOrNull { name -> dir.findFileByRelativePath(name)?.takeUnless { it.isDirectory } }
    return file?.let(manager::findFile) ?: manager.findDirectory(dir)
}

/** What a literal points at, if it names a project that exists on disk. */
internal fun navigationTarget(context: ScriptContext, literal: PathLiteral): Pair<String, PsiFileSystemItem>? {
    val path = literal.absolutePath(context.currentProject) ?: return null
    val entry = context.find(path) ?: return null
    val target = navigationTarget(literal.element.project, context.view, entry) ?: return null
    return path to target
}
