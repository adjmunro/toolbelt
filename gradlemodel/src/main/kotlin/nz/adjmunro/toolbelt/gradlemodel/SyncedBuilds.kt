package nz.adjmunro.toolbelt.gradlemodel

import com.intellij.openapi.externalSystem.model.ProjectKeys
import com.intellij.openapi.externalSystem.service.project.ProjectDataManager
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.ModificationTracker
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import org.jetbrains.plugins.gradle.util.GradleConstants
import org.jetbrains.plugins.gradle.util.gradleIdentityPathOrNull
import org.jetbrains.plugins.gradle.util.gradlePathOrNull

/** A build as the last sync that worked left it. */
data class SyncedBuild(
    val root: String,
    val mainRoot: String,
    /** Directory by project path. */
    val projects: Map<String, String>,
    val syncedAt: Long,
    /** What the root project is called, if the model says. */
    val name: String?,
    /** What Gradle puts before the path of each of its projects, such as `:build-logic`. Empty for the main build. */
    val prefix: String,
    /** Whether a sync has failed since. */
    val isStale: Boolean,
) {
    /** Whether [file] has been changed since, saved or not. */
    fun isOlderThan(file: VirtualFile): Boolean =
        file.timeStamp > syncedAt || FileDocumentManager.getInstance().isFileModified(file)
}

private class SyncedModule(val build: String, val path: String, val dir: String, val name: String)

/**
 * The builds in the IDE's synced Gradle model. The IDE keeps the last good one after a sync that failed, and so does
 * this, marked as stale. A project that has never synced contributes nothing.
 */
fun syncedBuilds(project: Project): List<SyncedBuild> =
    CachedValuesManager.getManager(project).getCachedValue(project) {
        CachedValueProvider.Result.create(readSyncedBuilds(project), syncTracker(project))
    }

private fun readSyncedBuilds(project: Project): List<SyncedBuild> = gradleData(project).flatMap { info ->
    val structure = info.externalProjectStructure
    if (structure == null || info.lastSuccessfulImportTimestamp <= 0) return@flatMap emptyList()
    val mainRoot = structure.data.linkedExternalProjectPath
    ExternalSystemApiUtil.findAll(structure, ProjectKeys.MODULE)
        .mapNotNull { node ->
            val path = node.data.gradlePathOrNull ?: return@mapNotNull null
            val identity = node.data.gradleIdentityPathOrNull ?: path
            // `:included:a` with path `:a` belongs to the included build `:included`.
            SyncedModule(identity.removeSuffix(path), path, node.data.linkedExternalProjectPath, node.data.externalName)
        }
        .groupBy { it.build }
        .mapNotNull { (prefix, modules) ->
            val root = modules.firstOrNull { it.path == ":" } ?: return@mapNotNull null
            // A name with a colon in it is the IDE's own, not Gradle's.
            val name = root.name.takeUnless { it.isBlank() || ':' in it }
            SyncedBuild(
                root.dir, mainRoot, modules.associate { it.path to it.dir }, info.lastSuccessfulImportTimestamp, name, prefix,
                isStale = info.lastSuccessfulImportTimestamp < info.lastImportTimestamp,
            )
        }
}

private fun gradleData(project: Project) =
    ProjectDataManager.getInstance().getExternalProjectsData(project, GradleConstants.SYSTEM_ID)

/** Changes whenever a sync, successful or not, replaces the model. */
fun syncTracker(project: Project) = ModificationTracker {
    gradleData(project).fold(0L) { stamp, info ->
        31 * stamp + info.externalProjectPath.hashCode() + 17 * info.lastImportTimestamp +
            info.lastSuccessfulImportTimestamp
    }
}

/** In Gradle's order: with both in a folder, it takes the Groovy one and ignores the other. */
val SETTINGS_FILE_NAMES = listOf("settings.gradle", "settings.gradle.kts")

fun settingsFileIn(dir: VirtualFile): VirtualFile? = SETTINGS_FILE_NAMES.firstNotNullOfOrNull(dir::findChild)
