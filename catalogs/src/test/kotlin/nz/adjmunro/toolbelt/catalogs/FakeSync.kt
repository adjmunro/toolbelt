package nz.adjmunro.toolbelt.catalogs

import com.intellij.openapi.externalSystem.model.DataNode
import com.intellij.openapi.externalSystem.model.ProjectKeys
import com.intellij.openapi.externalSystem.model.internal.InternalExternalProjectInfo
import com.intellij.openapi.externalSystem.model.project.LibraryData
import com.intellij.openapi.externalSystem.model.project.LibraryDependencyData
import com.intellij.openapi.externalSystem.model.project.LibraryLevel
import com.intellij.openapi.externalSystem.model.project.ModuleData
import com.intellij.openapi.externalSystem.model.project.ProjectData
import com.intellij.openapi.externalSystem.model.project.repository.ProjectRepositoryData
import com.intellij.openapi.externalSystem.model.project.repository.UrlRepositoryData
import com.intellij.openapi.externalSystem.service.project.manage.ExternalProjectsDataStorage
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.backend.workspace.WorkspaceModel
import com.intellij.platform.backend.workspace.toVirtualFileUrl
import com.intellij.platform.externalSystem.impl.workspaceModel.ExternalProjectEntity
import com.intellij.platform.externalSystem.impl.workspaceModel.ExternalProjectEntityId
import com.intellij.platform.workspace.storage.EntitySource
import com.intellij.testFramework.PlatformTestUtil
import org.jetbrains.plugins.gradle.model.projectModel.GradleBuildEntity
import org.jetbrains.plugins.gradle.model.projectModel.gradleBuilds
import org.jetbrains.plugins.gradle.model.versionCatalogs.GradleVersionCatalogEntity
import org.jetbrains.plugins.gradle.model.versionCatalogs.versionCatalogs
import org.jetbrains.plugins.gradle.util.GradleConstants
import org.jetbrains.plugins.gradle.util.gradlePath

/** Leaves in the IDE what a Gradle sync would, without running Gradle. */
internal object FakeSync {
    /** [modules] maps a Gradle path to the `group:name:version` of each library on its class path. */
    fun run(
        project: Project, root: String, modules: Map<String, List<String>>, importedAt: Long = Long.MAX_VALUE, repositories: List<ProjectRepositoryData> = emptyList(),
    ) {
        store(project, root, modules, importedAt, repositories)
        refreshOpenEditors(project)
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    }

    /** The next test gets the same project, so take the model out again. */
    fun clear(project: Project) {
        for (synced in ExternalProjectsDataStorage.getInstance(project).list(GradleConstants.SYSTEM_ID)) {
            store(project, synced.externalProjectPath, emptyMap(), 0, emptyList())
        }
        catalogs(project, emptyMap())
    }

    /** The catalogues of each build, by the folder of the build and then by the name that its settings script gives them. */
    fun catalogs(project: Project, builds: Map<VirtualFile, Map<String, VirtualFile>>) = WriteAction.run<Throwable> {
        val model = WorkspaceModel.getInstance(project)
        val urls = model.getVirtualFileUrlManager()
        model.updateProjectModel("Fake sync") { storage ->
            storage.entities(ExternalProjectEntity::class.java).toList().forEach(storage::removeEntity)
            for ((root, catalogs) in builds) {
                storage addEntity ExternalProjectEntity(root.path, Source) {
                    gradleBuilds = listOf(
                        GradleBuildEntity(ExternalProjectEntityId(root.path), root.name, root.toVirtualFileUrl(urls), Source) {
                            versionCatalogs = catalogs.map { (name, file) -> GradleVersionCatalogEntity(name, file.toVirtualFileUrl(urls), Source) }
                        },
                    )
                }
            }
        }
    }

    private object Source : EntitySource

    /** As the model has a repository that a build script declares. */
    fun repository(url: String, type: UrlRepositoryData.Type = UrlRepositoryData.Type.MAVEN): ProjectRepositoryData =
        UrlRepositoryData(GradleConstants.SYSTEM_ID, url, url, type)

    private fun store(
        project: Project, root: String, modules: Map<String, List<String>>, importedAt: Long, repositories: List<ProjectRepositoryData>,
    ) {
        val projectNode = DataNode(ProjectKeys.PROJECT, ProjectData(GradleConstants.SYSTEM_ID, "demo", root, root), null)
        repositories.forEach { projectNode.createChild(ProjectRepositoryData.KEY, it) }
        for ((path, libraries) in modules) {
            val module = ModuleData(path, GradleConstants.SYSTEM_ID, "JAVA_MODULE", path, root, "$root$path")
            module.gradlePath = path
            val node = projectNode.createChild(ProjectKeys.MODULE, module)
            for (name in libraries) {
                val library = LibraryData(GradleConstants.SYSTEM_ID, name)
                node.createChild(ProjectKeys.LIBRARY_DEPENDENCY, LibraryDependencyData(module, library, LibraryLevel.PROJECT))
            }
        }
        val info = InternalExternalProjectInfo(GradleConstants.SYSTEM_ID, root, projectNode)
        info.lastImportTimestamp = importedAt
        info.lastSuccessfulImportTimestamp = importedAt
        ExternalProjectsDataStorage.getInstance(project).update(info)
    }
}
