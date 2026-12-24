package dev.toolbelt.catalogs

import com.intellij.openapi.externalSystem.model.DataNode
import com.intellij.openapi.externalSystem.model.ProjectKeys
import com.intellij.openapi.externalSystem.model.project.LibraryData
import com.intellij.openapi.externalSystem.model.project.ProjectData
import com.intellij.openapi.externalSystem.service.project.ProjectDataManager
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import org.jetbrains.plugins.gradle.util.GradleConstants
import org.jetbrains.plugins.gradle.util.GradleModuleData

/** A Gradle project that has a library on its class path, and the version it got. */
internal data class Resolution(val version: String, val module: GradleModule)

internal data class GradleModule(
    /** The Gradle path, `:app`, or `:` for the root project. */
    val path: String,
    /** The build's root folder, which is where Gradle runs. */
    val buildPath: String,
)

/** Reads what the last Gradle sync left in the IDE. Never runs Gradle. */
internal object SyncedModel {
    fun projects(project: Project): List<DataNode<ProjectData>> =
        ProjectDataManager.getInstance().getExternalProjectsData(project, GradleConstants.SYSTEM_ID)
            .mapNotNull { it.externalProjectStructure }

    /**
     * What each artefact resolved to in the build that [catalog] belongs to. Empty if there was no sync, or the
     * catalogue has changed since, because then the model describes other versions than the ones on screen.
     */
    fun resolutions(project: Project, catalog: VirtualFile): Map<Coordinate, Set<Resolution>> {
        val root = CatalogFiles.buildRoot(catalog)?.path ?: return emptyMap()
        val info = ProjectDataManager.getInstance().getExternalProjectData(project, GradleConstants.SYSTEM_ID, root)
            ?: return emptyMap()
        val structure = info.externalProjectStructure ?: return emptyMap()
        val isUnsaved = FileDocumentManager.getInstance().isFileModified(catalog)
        if (isUnsaved || catalog.timeStamp > info.lastSuccessfulImportTimestamp) return emptyMap()

        val result = HashMap<Coordinate, MutableSet<Resolution>>()
        for (module in ExternalSystemApiUtil.findAll(structure, ProjectKeys.MODULE)) {
            // The identity path also works for projects of an included build, run from the root one.
            val path = GradleModuleData(module).run { gradleIdentityPathOrNull ?: gradlePathOrNull } ?: continue
            val gradleModule = GradleModule(path, info.externalProjectPath)
            // Libraries hang off the module, or off its source sets, depending on the kind of module.
            for (library in ExternalSystemApiUtil.findAllRecursively(module, ProjectKeys.LIBRARY_DEPENDENCY)) {
                val (coordinate, version) = coordinates(library.data.target) ?: continue
                result.getOrPut(coordinate) { LinkedHashSet() } += Resolution(version, gradleModule)
            }
        }
        return result
    }

    /**
     * Multiplatform libraries resolve to an artefact per platform, so `okhttp` turns up as `okhttp-jvm` or
     * `okhttp-android`.
     */
    fun Map<Coordinate, Set<Resolution>>.of(coordinate: Coordinate): Set<Resolution> =
        this[coordinate] ?: PLATFORM_SUFFIXES.flatMapTo(LinkedHashSet()) { this[coordinate.copy(name = coordinate.name + it)].orEmpty() }

    private val PLATFORM_SUFFIXES = listOf("-jvm", "-android")

    private fun coordinates(library: LibraryData): Pair<Coordinate, String>? {
        val group = library.groupId
        val name = library.artifactId
        val version = library.version
        if (group != null && name != null && version != null) return Coordinate(group, name) to version
        // Android's sync only names the library: "androidx.core:core:1.13.0@aar".
        val parts = library.externalName.substringBefore('@').split(":")
        if (parts.size < 3 || parts.any { it.isBlank() || '/' in it }) return null
        return Coordinate(parts[0], parts[1]) to parts.last()
    }
}
