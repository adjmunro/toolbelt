package nz.adjmunro.toolbelt.projectpaths

import com.intellij.openapi.externalSystem.model.ProjectKeys
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskType
import com.intellij.openapi.externalSystem.service.internal.ExternalSystemProcessingManager
import com.intellij.openapi.externalSystem.service.project.ProjectDataManager
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil
import com.intellij.openapi.fileEditor.FileDocumentManager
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

    /**
     * Whether [path] could be a project Gradle would find but we can't: the settings script includes some
     * in code we can't read, and it has changed since the sync or there is a module where [path] points.
     */
    fun mayHaveUnread(path: String): Boolean {
        if (settings?.hidesIncludes != true) return false
        val file = settingsFileIn(root) ?: return false
        val syncedAt = synced?.syncedAt ?: return true
        if (file.timeStamp > syncedAt || FileDocumentManager.getInstance().isFileModified(file)) return true
        val directory = root.findFileByRelativePath(path.removePrefix(":").replace(':', '/'))
        return directory?.children.orEmpty().any { it.name.endsWith(".gradle") || it.name.endsWith(".gradle.kts") }
    }
}

internal data class SyncedBuild(
    val root: String,
    val mainRoot: String,
    /** Directory by project path. */
    val projects: Map<String, String>,
    val syncedAt: Long,
)

/**
 * The builds in the IDE's synced Gradle model. A project that has not synced successfully, or whose
 * last sync failed, contributes nothing.
 */
internal fun syncedBuilds(project: Project): List<SyncedBuild> =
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
            Triple(identity.removeSuffix(path), path, node.data.linkedExternalProjectPath)
        }
        .groupBy { it.first }
        .mapNotNull { (_, modules) ->
            val root = modules.firstOrNull { it.second == ":" }?.third ?: return@mapNotNull null
            SyncedBuild(root, mainRoot, modules.associate { it.second to it.third }, info.lastSuccessfulImportTimestamp)
        }
}

internal fun isSyncing(project: Project): Boolean =
    ExternalSystemProcessingManager.getInstance()
        .hasTaskOfTypeInProgress(ExternalSystemTaskType.RESOLVE_PROJECT, project)

private fun gradleData(project: Project) =
    ProjectDataManager.getInstance().getExternalProjectsData(project, GradleConstants.SYSTEM_ID)

/** Changes whenever a sync, successful or not, replaces the model. */
private fun syncTracker(project: Project) = ModificationTracker {
    gradleData(project).fold(0L) { stamp, info ->
        31 * stamp + info.externalProjectPath.hashCode() + 17 * info.lastImportTimestamp +
            info.lastSuccessfulImportTimestamp
    }
}

internal val SETTINGS_FILE_NAMES = listOf("settings.gradle.kts", "settings.gradle")

internal fun settingsFileIn(dir: VirtualFile): VirtualFile? = SETTINGS_FILE_NAMES.firstNotNullOfOrNull(dir::findChild)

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
    for (include in settings?.includes.orEmpty()) {
        // `include(":a:b")` creates `:a` too.
        generateSequence(include) { it.substringBeforeLast(':').ifEmpty { null } }.forEach(::add)
    }

    val synced = syncedBuilds(project).filter { FileUtil.pathsEqual(it.root, root.path) }
    for (build in synced) {
        for ((path, dir) in build.projects) {
            projects[path] = ProjectEntry(dir, settings?.buildFileNames?.get(path))
        }
    }
    return BuildView(root, projects, settings, synced.firstOrNull())
}
