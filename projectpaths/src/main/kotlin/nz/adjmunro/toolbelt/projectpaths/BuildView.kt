package nz.adjmunro.toolbelt.projectpaths

import com.intellij.openapi.project.Project
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.psi.PsiManager
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import nz.adjmunro.toolbelt.gradlemodel.SyncedBuild
import nz.adjmunro.toolbelt.gradlemodel.script.SettingsScript
import nz.adjmunro.toolbelt.gradlemodel.script.settingsScript
import nz.adjmunro.toolbelt.gradlemodel.settingsFileIn
import nz.adjmunro.toolbelt.gradlemodel.syncTracker
import nz.adjmunro.toolbelt.gradlemodel.syncedBuilds

internal data class ProjectEntry(
    /** Absolute, with `/` separators. */
    val dir: String,
    val buildFileName: String? = null,
)

/** The projects of one Gradle build: a root build, or one of the builds a composite includes. */
internal data class BuildView(
    val root: VirtualFile,
    /** By full path, `:` being the root. */
    val projects: Map<String, ProjectEntry>,
    val settings: SettingsScript?,
    /** The synced model this build came from, or null before a sync. */
    val synced: SyncedBuild?,
) {
    fun pathOf(dir: VirtualFile): String? =
        projects.entries.firstOrNull { FileUtil.pathsEqual(it.value.dir, dir.path) }?.key

    fun directoryOf(entry: ProjectEntry): VirtualFile? = root.fileSystem.findFileByPath(entry.dir)

    /** The build script of [entry], or null if it has none. */
    fun buildScriptOf(entry: ProjectEntry): VirtualFile? {
        val dir = directoryOf(entry)?.takeIf { it.isDirectory } ?: return null
        // The last two follow the usual `buildFileName = "${name}.gradle.kts"` convention, which the
        // settings script computes and so can't be read from it.
        val names = listOfNotNull(
            entry.buildFileName,
            // Gradle takes the Groovy one if there are both.
            "build.gradle",
            "build.gradle.kts",
            "${dir.name}.gradle",
            "${dir.name}.gradle.kts",
        )
        return names.firstNotNullOfOrNull { name -> dir.findFileByRelativePath(name)?.takeUnless { it.isDirectory } }
    }

    /**
     * Whether [path] could be a project Gradle would find but we can't: the settings script includes some
     * in code we can't read, and it has changed since the sync or there is a module where [path] points.
     */
    fun mayHaveUnread(path: String): Boolean {
        if (settings?.hidesIncludes != true) return false
        val file = settingsFileIn(root) ?: return false
        if (synced == null || synced.isOlderThan(file)) return true
        val directory = root.findFileByRelativePath(path.removePrefix(":").replace(':', '/'))
        return directory?.children.orEmpty().any { it.name.endsWith(".gradle") || it.name.endsWith(".gradle.kts") }
    }
}

/** The builds whose last sync worked. After a failed one the model is out of date, and would flag paths that are right. */
internal fun currentBuilds(project: Project): List<SyncedBuild> = syncedBuilds(project).filterNot { it.isStale }

/**
 * The build rooted at [root]: the synced model, plus whatever the settings script adds, so a module
 * included since the last sync is already known.
 */
internal fun buildView(project: Project, root: VirtualFile): BuildView? {
    val directory = PsiManager.getInstance(project).findDirectory(root) ?: return null
    return CachedValuesManager.getCachedValue(directory) {
        val dir = directory.virtualFile
        val settingsFile = settingsFileIn(dir)?.let(directory.manager::findFile)
        CachedValueProvider.Result.create(
            computeView(directory.project, dir, settingsFile?.let(::settingsScript)),
            listOfNotNull(
                syncTracker(directory.project),
                VirtualFileManager.VFS_STRUCTURE_MODIFICATIONS,
                settingsFile,
            ),
        )
    }
}

private fun computeView(project: Project, root: VirtualFile, settings: SettingsScript?): BuildView {
    val projects = sortedMapOf<String, ProjectEntry>()
    fun inRoot(relative: String): String =
        FileUtil.toCanonicalPath(if (FileUtil.isAbsolute(relative)) relative else "${root.path}/$relative", '/')

    fun add(path: String) {
        projects[path] = ProjectEntry(
            dir = inRoot(settings?.projectDirs?.get(path) ?: path.removePrefix(":").replace(':', '/')),
            buildFileName = settings?.buildFileNames?.get(path),
        )
    }

    projects[":"] = ProjectEntry(root.path, settings?.buildFileNames?.get(":"))
    settings?.paths?.forEach(::add)

    val synced = currentBuilds(project).filter { FileUtil.pathsEqual(it.root, root.path) }
    for (build in synced) {
        for ((path, dir) in build.projects) {
            projects[path] = ProjectEntry(dir, settings?.buildFileNames?.get(path))
        }
    }
    return BuildView(root, projects, settings, synced.firstOrNull())
}
