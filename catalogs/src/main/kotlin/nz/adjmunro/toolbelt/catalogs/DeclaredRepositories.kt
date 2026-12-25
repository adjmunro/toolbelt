package nz.adjmunro.toolbelt.catalogs

import com.intellij.openapi.application.readAction
import com.intellij.openapi.externalSystem.model.project.repository.ProjectRepositoryData
import com.intellij.openapi.externalSystem.model.project.repository.UrlRepositoryData
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.SmartPsiElementPointer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.toml.lang.psi.TomlFile
import java.net.URI
import java.nio.file.Path

/** The repositories Gradle would use for a catalogue's entries. Empty lists where that can't be known. */
internal class DeclaredRepositories(val dependencies: List<Repository>, val plugins: List<Repository>) {
    companion object {
        private val NONE = DeclaredRepositories(emptyList(), emptyList())

        private class Scripts(val settings: String, val rootBuild: String?, val synced: List<Repository>?)

        suspend fun of(project: Project, catalog: SmartPsiElementPointer<TomlFile>): DeclaredRepositories {
            val scripts = readAction { catalog.element?.let { scripts(project, it) } } ?: return NONE
            return withContext(Dispatchers.IO) {
                val settings = RepositoryScripts.settings(scripts.settings)
                val hidesSome = settings.hidesSome || GradleHome.hasRepositoriesOfItsOwn(project)
                DeclaredRepositories(
                    dependencies(settings, scripts, hidesSome),
                    if (hidesSome) emptyList() else settings.plugins ?: listOf(Repository(PublicRepositories.pluginPortal)),
                )
            }
        }

        /**
         * Unless the settings forbid it, any module can bring its own repositories and then ignores the ones in
         * settings. Only a sync tells whether one does, so before that nothing is known.
         */
        private fun dependencies(settings: SettingsRepositories, scripts: Scripts, hidesSome: Boolean): List<Repository> {
            val own = settings.dependencies
            if (settings.overridesProjects) return if (hidesSome) emptyList() else own
            val synced = scripts.synced ?: return emptyList()
            // The model has no filters. The root script may, if it is where these come from.
            val projects = scripts.rootBuild?.let(RepositoryScripts::rootBuild)?.takeIf { it.sameAs(synced) } ?: synced
            return when {
                // Whatever is out of sight didn't turn up in the model either.
                hidesSome && projects.all { it.isPublic } -> emptyList()
                projects.isEmpty() -> own
                own.isEmpty() -> projects
                hidesSome -> emptyList()
                own.sameAs(projects) -> own
                // Some modules use one list and some the other. That only matters if there is a secret to keep.
                (own + projects).all { it.isPublic } -> (own + projects).distinctBy { it.url }
                else -> emptyList()
            }
        }

        private fun List<Repository>.sameAs(other: List<Repository>): Boolean {
            fun List<Repository>.places() = map { it.url ?: it.folder }.distinct()
            return none { it.url == null && it.folder == null } && places() == other.places()
        }

        private fun scripts(project: Project, catalog: TomlFile): Scripts? {
            val file = catalog.originalFile.virtualFile ?: return null
            // A file from elsewhere belongs to a build that nobody has said they trust.
            if (!ProjectFileIndex.getInstance(project).isInProject(file)) return null
            val settings = CatalogFiles.settingsScript(file) ?: return null
            val root = settings.parent
            return Scripts(
                text(settings) ?: return null,
                listOf("build.gradle", "build.gradle.kts").firstNotNullOfOrNull { root.findChild(it) }?.let(::text),
                synced(project, root),
            )
        }

        private fun text(file: VirtualFile): String? = FileDocumentManager.getInstance().getDocument(file)?.text

        /** Every repository that a build script declares in some module, or null if there was no sync. */
        private fun synced(project: Project, root: VirtualFile): List<Repository>? {
            val structure = SyncedModel.info(project, root)?.takeIf { it.lastSuccessfulImportTimestamp > 0 }?.externalProjectStructure ?: return null
            val found = ExternalSystemApiUtil.findAll(structure, ProjectRepositoryData.KEY).map { fromModel(it.data) }
            // Without the filters there is no telling which group belongs to a private one.
            return if (found.all { it.isPublic || it.folder != null }) found else found.map { Repository(it.url, UNCLEAR, folder = it.folder) }
        }

        private val UNCLEAR = ContentFilter(isUnclear = true)

        private fun fromModel(data: ProjectRepositoryData): Repository {
            val address = (data as? UrlRepositoryData)?.takeIf { it.type == UrlRepositoryData.Type.MAVEN }?.url ?: return Repository.UNKNOWN
            if (address.startsWith("file:")) {
                val folder = runCatching { Path.of(URI(address)) }.getOrNull()
                return Repository(null, folder = folder)
            }
            return Repository(RepositoryAddress.clean(address))
        }
    }
}
