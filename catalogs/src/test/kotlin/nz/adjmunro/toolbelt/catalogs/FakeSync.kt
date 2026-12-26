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
import com.intellij.openapi.project.Project
import com.intellij.testFramework.PlatformTestUtil
import org.jetbrains.plugins.gradle.model.VersionCatalogsModel
import org.jetbrains.plugins.gradle.model.data.BuildScriptClasspathData
import org.jetbrains.plugins.gradle.util.GradleConstants
import org.jetbrains.plugins.gradle.util.gradlePath

/** Leaves in the IDE what a Gradle sync would, without running Gradle. */
internal object FakeSync {
    /**
     * [modules] maps a Gradle path to the `group:name:version` of each library on its class path, and [catalogs] the name of
     * a catalogue to its file.
     */
    fun run(
        project: Project, root: String, modules: Map<String, List<String>>, importedAt: Long = Long.MAX_VALUE,
        repositories: List<ProjectRepositoryData> = emptyList(), catalogs: Map<String, String> = emptyMap(),
    ) {
        store(project, root, modules, importedAt, repositories, catalogs)
        refreshOpenEditors(project)
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    }

    /** The next test gets the same project, so take the model out again. */
    fun clear(project: Project) {
        for (synced in ExternalProjectsDataStorage.getInstance(project).list(GradleConstants.SYSTEM_ID)) {
            store(project, synced.externalProjectPath, emptyMap(), 0, emptyList(), emptyMap())
        }
    }

    /** As the model has a repository that a build script declares. */
    fun repository(url: String, type: UrlRepositoryData.Type = UrlRepositoryData.Type.MAVEN): ProjectRepositoryData =
        UrlRepositoryData(GradleConstants.SYSTEM_ID, url, url, type)

    private fun store(
        project: Project, root: String, modules: Map<String, List<String>>, importedAt: Long,
        repositories: List<ProjectRepositoryData>, catalogs: Map<String, String>,
    ) {
        val projectNode = DataNode(ProjectKeys.PROJECT, ProjectData(GradleConstants.SYSTEM_ID, "demo", root, root), null)
        repositories.forEach { projectNode.createChild(ProjectRepositoryData.KEY, it) }
        projectNode.createChild(BuildScriptClasspathData.VERSION_CATALOGS, VersionCatalogsModel { catalogs })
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
