package nz.adjmunro.toolbelt.catalogs

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.externalSystem.model.DataNode
import com.intellij.openapi.externalSystem.model.ExternalProjectInfo
import com.intellij.openapi.externalSystem.model.ProjectKeys
import com.intellij.openapi.externalSystem.model.project.LibraryData
import com.intellij.openapi.externalSystem.model.project.ProjectData
import com.intellij.openapi.externalSystem.service.project.ProjectDataManager
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.backend.workspace.WorkspaceModel
import com.intellij.platform.backend.workspace.virtualFile
import com.intellij.psi.PsiFile
import org.jetbrains.plugins.gradle.model.versionCatalogs.GradleVersionCatalogEntity
import org.jetbrains.plugins.gradle.util.GradleConstants
import org.jetbrains.plugins.gradle.util.GradleModuleData
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap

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
    /** The last sync of the build in [root]. */
    fun info(project: Project, root: VirtualFile): ExternalProjectInfo? =
        ProjectDataManager.getInstance().getExternalProjectData(project, GradleConstants.SYSTEM_ID, root.path)

    /** The catalogues that [script]'s build has, by the name its settings script gives them. */
    fun catalogsFor(script: PsiFile): Map<String, VirtualFile> {
        val file = script.originalFile.virtualFile ?: return emptyMap()
        val catalogs = catalogs(script.project)
        // The innermost build. A module can also be outside the folder of its build, but then we can't tell which one it is.
        val build = catalogs.map { it.build }.filter { VfsUtilCore.isAncestor(it, file, false) }.maxByOrNull { it.path.length }
        return catalogs.filter { build == null || it.build == build }.associate { it.name to it.file }
    }

    /** The names that settings scripts give to [catalog], or none if no synced build uses it. */
    fun namesOf(project: Project, catalog: VirtualFile): List<String> {
        val uses = catalogs(project).filter { it.file.canonicalPath == catalog.canonicalPath }
        // Another build can use the same file under another name.
        val ownBuild = CatalogFiles.buildRoot(catalog)?.canonicalPath
        return uses.filter { it.build.canonicalPath == ownBuild }.ifEmpty { uses }.map { it.name }
    }

    private class SyncedCatalog(val name: String, val file: VirtualFile, val build: VirtualFile)

    /** Unlike the older `VersionCatalogsLocator`, this knows the catalogues of included builds. */
    private fun catalogs(project: Project): List<SyncedCatalog> =
        WorkspaceModel.getInstance(project).currentSnapshot.entities(GradleVersionCatalogEntity::class.java).mapNotNull {
            SyncedCatalog(it.name, it.url.virtualFile ?: return@mapNotNull null, it.build.url.virtualFile ?: return@mapNotNull null)
        }.toList()

    /**
     * What each artefact resolved to in the build that [catalog] belongs to. Empty if there was no sync, or the
     * catalogue has changed since, because then the model describes other versions than the ones on screen.
     */
    fun resolutions(project: Project, catalog: VirtualFile): Map<Coordinate, Set<Resolution>> {
        val info = CatalogFiles.buildRoot(catalog)?.let { info(project, it) } ?: return emptyMap()
        val structure = info.externalProjectStructure ?: return emptyMap()
        val isUnsaved = FileDocumentManager.getInstance().isFileModified(catalog)
        if (isUnsaved || catalog.timeStamp > info.lastSuccessfulImportTimestamp) return emptyMap()
        return project.service<ResolutionCache>().get(structure, info.externalProjectPath)
    }

    /** Goes through every library of every module, which is a lot in a big build, so once per sync. */
    @Service(Service.Level.PROJECT)
    private class ResolutionCache {
        private class Entry(val structure: WeakReference<DataNode<ProjectData>>, val resolutions: Map<Coordinate, Set<Resolution>>)

        private val entries = ConcurrentHashMap<String, Entry>()

        fun get(structure: DataNode<ProjectData>, buildPath: String): Map<Coordinate, Set<Resolution>> {
            // Every sync stores a new structure.
            entries[buildPath]?.takeIf { it.structure.get() === structure }?.let { return it.resolutions }
            return collect(structure, buildPath).also { entries[buildPath] = Entry(WeakReference(structure), it) }
        }
    }

    private fun collect(structure: DataNode<ProjectData>, buildPath: String): Map<Coordinate, Set<Resolution>> {
        val result = HashMap<Coordinate, MutableSet<Resolution>>()
        for (module in ExternalSystemApiUtil.findAll(structure, ProjectKeys.MODULE)) {
            ProgressManager.checkCanceled()
            // The identity path also works for projects of an included build, run from the root one.
            val path = GradleModuleData(module).run { gradleIdentityPathOrNull ?: gradlePathOrNull } ?: continue
            val gradleModule = GradleModule(path, buildPath)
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
