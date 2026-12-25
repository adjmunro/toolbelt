package nz.adjmunro.toolbelt.gradlemodel

import com.intellij.openapi.externalSystem.model.ProjectKeys
import com.intellij.openapi.externalSystem.service.project.ProjectDataManager
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.ModificationTracker
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.psi.PsiManager
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import org.jetbrains.plugins.gradle.util.GradleConstants
import org.jetbrains.plugins.gradle.util.gradleIdentityPathOrNull
import org.jetbrains.plugins.gradle.util.gradlePathOrNull

data class ProjectEntry(
    /** Absolute, with `/` separators. */
    val dir: String,
    val buildFileName: String? = null,
)

/** The projects of one Gradle build: a root build, or one of the builds a composite includes. */
data class BuildView(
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
            "build.gradle.kts",
            "build.gradle",
            "${dir.name}.gradle.kts",
            "${dir.name}.gradle",
        )
        return names.firstNotNullOfOrNull { name -> dir.findFileByRelativePath(name)?.takeUnless { it.isDirectory } }
    }

    /** Whether the settings script may name projects that the synced model doesn't have, or no longer name some it has. */
    val isAheadOfSync: Boolean
        get() {
            val file = settingsFileIn(root) ?: return false
            val syncedAt = synced?.syncedAt ?: return true
            return file.timeStamp > syncedAt || FileDocumentManager.getInstance().isFileModified(file)
        }

    /**
     * Whether [path] could be a project Gradle would find but we can't: the settings script includes some
     * in code we can't read, and it has changed since the sync or there is a module where [path] points.
     */
    fun mayHaveUnread(path: String): Boolean {
        if (settings?.hidesIncludes != true || settingsFileIn(root) == null) return false
        if (isAheadOfSync) return true
        val directory = root.findFileByRelativePath(path.removePrefix(":").replace(':', '/'))
        return directory?.children.orEmpty().any { it.name.endsWith(".gradle") || it.name.endsWith(".gradle.kts") }
    }
}

data class SyncedBuild(
    val root: String,
    val mainRoot: String,
    /** Directory by project path. */
    val projects: Map<String, String>,
    val syncedAt: Long,
    /** What the root project is called, if the model says. */
    val name: String?,
)

private class SyncedModule(val build: String, val path: String, val dir: String, val name: String)

/**
 * The builds in the IDE's synced Gradle model. A project that has not synced successfully, or whose
 * last sync failed, contributes nothing.
 */
fun syncedBuilds(project: Project): List<SyncedBuild> =
    CachedValuesManager.getManager(project).getCachedValue(project) {
        CachedValueProvider.Result.create(readSyncedBuilds(project), syncTracker(project))
    }

private fun readSyncedBuilds(project: Project): List<SyncedBuild> = gradleData(project).flatMap { info ->
    val structure = info.externalProjectStructure
    if (structure == null || info.lastSuccessfulImportTimestamp < info.lastImportTimestamp) {
        return@flatMap emptyList()
    }
    val mainRoot = structure.data.linkedExternalProjectPath
    ExternalSystemApiUtil.findAll(structure, ProjectKeys.MODULE)
        .mapNotNull { node ->
            val path = node.data.gradlePathOrNull ?: return@mapNotNull null
            val identity = node.data.gradleIdentityPathOrNull ?: path
            // `:included:a` with path `:a` belongs to the included build `:included`.
            SyncedModule(identity.removeSuffix(path), path, node.data.linkedExternalProjectPath, node.data.externalName)
        }
        .groupBy { it.build }
        .mapNotNull { (_, modules) ->
            val root = modules.firstOrNull { it.path == ":" } ?: return@mapNotNull null
            // A name with a colon in it is the IDE's own, not Gradle's.
            val name = root.name.takeUnless { it.isBlank() || ':' in it }
            SyncedBuild(root.dir, mainRoot, modules.associate { it.path to it.dir }, info.lastSuccessfulImportTimestamp, name)
        }
}

private fun gradleData(project: Project) =
    ProjectDataManager.getInstance().getExternalProjectsData(project, GradleConstants.SYSTEM_ID)

/** Changes whenever a sync, successful or not, replaces the model. */
private fun syncTracker(project: Project) = ModificationTracker {
    gradleData(project).fold(0L) { stamp, info ->
        31 * stamp + info.externalProjectPath.hashCode() + 17 * info.lastImportTimestamp +
            info.lastSuccessfulImportTimestamp
    }
}

val SETTINGS_FILE_NAMES = listOf("settings.gradle.kts", "settings.gradle")

fun settingsFileIn(dir: VirtualFile): VirtualFile? = SETTINGS_FILE_NAMES.firstNotNullOfOrNull(dir::findChild)

/**
 * The build rooted at [root]: the synced model, plus whatever the settings script adds, so a module
 * included since the last sync is already known.
 */
fun buildView(project: Project, root: VirtualFile): BuildView? {
    val directory = PsiManager.getInstance(project).findDirectory(root) ?: return null
    return CachedValuesManager.getCachedValue(directory) {
        val dir = directory.virtualFile
        val settingsFile = settingsFileIn(dir)?.let(directory.manager::findFile)
        CachedValueProvider.Result.create(
            computeView(directory.project, dir, settingsFile?.let(SettingsScript::parse)),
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

    val synced = syncedBuilds(project).filter { FileUtil.pathsEqual(it.root, root.path) }
    for (build in synced) {
        for ((path, dir) in build.projects) {
            projects[path] = ProjectEntry(dir, settings?.buildFileNames?.get(path))
        }
    }
    return BuildView(root, projects, settings, synced.firstOrNull())
}

/** Directories with a build script, leaving out other builds and anything generated. */
fun moduleDirectories(root: VirtualFile, depth: Int = 4): Sequence<VirtualFile> = sequence {
    if (depth == 0) return@sequence
    for (dir in root.children) {
        ProgressManager.checkCanceled()
        val name = dir.name
        if (!dir.isDirectory || name.startsWith(".") || name in SKIPPED_DIRECTORIES) continue
        if (settingsFileIn(dir) != null) continue
        if (dir.findChild("build.gradle.kts") != null || dir.findChild("build.gradle") != null) yield(dir)
        yieldAll(moduleDirectories(dir, depth - 1))
    }
}

private val SKIPPED_DIRECTORIES = setOf("build", "src", "buildSrc", "node_modules", "gradle")
