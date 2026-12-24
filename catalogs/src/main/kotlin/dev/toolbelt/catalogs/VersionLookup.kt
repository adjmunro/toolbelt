package dev.toolbelt.catalogs

import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.externalSystem.model.project.repository.ProjectRepositoryData
import com.intellij.openapi.externalSystem.model.project.repository.UrlRepositoryData
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.createSmartPointer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import org.jetbrains.plugins.gradle.settings.GradleSettings
import org.toml.lang.psi.TomlFile
import java.util.concurrent.ConcurrentHashMap

/** Where an artefact was found, and its versions there. */
internal class Published(val repository: String, val versions: Set<String>)

/** Knows which versions exist for the artefacts in a project's catalogues. */
@Service(Service.Level.PROJECT)
internal class VersionLookup(private val project: Project, private val scope: CoroutineScope) {
    private data class Query(val coordinate: Coordinate, val isPlugin: Boolean)
    private class Result(val published: Published?, val time: Long)

    /** Replaced as a whole on [reset], so that a lookup still under way can't write to the new one. */
    @Volatile private var results = ConcurrentHashMap<Query, Result>()
    private val running = ConcurrentHashMap.newKeySet<VirtualFile>()

    val isBusy: Boolean get() = running.isNotEmpty()

    /** Never blocks and never goes online. Null if nothing is known yet, or nobody has the artefact. */
    fun known(dependency: Dependency): Published? = results[query(dependency)]?.published

    /** The same by coordinate, or an empty set. */
    fun versions(coordinate: Coordinate): Set<String> =
        results.entries.firstOrNull { it.key.coordinate == coordinate }?.value?.published?.versions.orEmpty()

    /**
     * Looks up every versioned entry of [catalog] in the background, if that hasn't been done lately, and
     * redraws the editors when something new turns up. Does nothing unless the file is open in an editor.
     */
    fun refresh(catalog: TomlFile) {
        if (!CatalogFiles.isOpen(catalog)) return
        val file = catalog.originalFile.virtualFile ?: return
        val now = client.clock()
        val results = results
        val due = Catalog.of(catalog).dependencies.filter { it.version != null }.map(::query).distinct()
            .filter { query -> results[query].let { it == null || now - it.time > RECHECK_MS } }
        if (due.isEmpty() || !running.add(file)) return
        val pointer = catalog.createSmartPointer()
        scope.launch {
            try {
                val repositories = readAction { pointer.element?.let(::repositories) } ?: return@launch
                val changed = coroutineScope {
                    due.map { query ->
                        async {
                            val published = lookUp(query, repositories)
                            val before = results.put(query, Result(published, now))
                            before?.published?.versions != published?.versions
                        }
                    }.awaitAll().any { it }
                }
                if (changed) refreshOpenEditors(project)
            } finally {
                running.remove(file)
                // Reset in the meantime, so the open catalogue still needs its answers.
                if (results !== this@VersionLookup.results) refreshOpenEditors(project)
            }
        }
    }

    private suspend fun lookUp(query: Query, repositories: DeclaredRepositories): Published? {
        val declared = if (query.isPlugin) repositories.plugins else repositories.dependencies
        val plan = LookupPlan.of(query.coordinate, query.isPlugin, declared)
        var mayAskOutside = true
        for (repository in plan.declared) {
            val answer = repository.url?.let { client.versions(it, query.coordinate, ::isOnline) } ?: Answer.Unknown
            if (answer is Answer.Found) return Published(repository.url!!, answer.versions)
            // It may well be a private artefact that we can't see without a login.
            if (answer == Answer.Unknown && !repository.isPublic) mayAskOutside = false
        }
        if (!mayAskOutside) return null
        for (url in plan.extra) {
            val answer = client.versions(url, query.coordinate, ::isOnline)
            if (answer is Answer.Found) return Published(url, answer.versions)
        }
        return null
    }

    /** Forgets what is known so the next look at an open catalogue starts again, for when the rules change. */
    fun reset() {
        results = ConcurrentHashMap()
    }

    fun isOnline(): Boolean =
        CatalogsSettings.isOn { it.network } && !GradleSettings.getInstance(project).isOfflineWork

    private fun query(dependency: Dependency) = Query(dependency.coordinate, dependency is PluginEntry)

    private fun repositories(catalog: TomlFile): DeclaredRepositories {
        val root = catalog.originalFile.virtualFile?.let(CatalogFiles::buildRoot) ?: return DeclaredRepositories.NONE
        val fromScripts = SCRIPTS.mapNotNull { root.findChild(it) }
            .map { RepositoryScripts.parse(FileDocumentManager.getInstance().getDocument(it)?.text.orEmpty()) }
            .fold(DeclaredRepositories.NONE, DeclaredRepositories::plus)
        // Repositories added by a plugin or built from variables are only in the synced model.
        val known = (fromScripts.dependencies + fromScripts.plugins).mapTo(mutableSetOf()) { it.url }
        val fromModel = SyncedModel.projects(project)
            .flatMap { ExternalSystemApiUtil.findAll(it, ProjectRepositoryData.KEY) }
            .mapNotNull { (it.data as? UrlRepositoryData)?.url }
            .filter { it.startsWith("http://") || it.startsWith("https://") }
            .map(PublicRepositories::canonical).distinct().filter { it !in known }
            .map { Repository(it) }
        // The model doesn't say which of them serve plugins. Ask the private ones, so that a plugin only they have
        // isn't looked for in public first.
        return fromScripts + DeclaredRepositories(fromModel, fromModel.filterNot { it.isPublic })
    }

    companion object {
        private val client get() = MavenClient.getInstance()
        private val SCRIPTS = listOf("settings.gradle.kts", "settings.gradle", "build.gradle.kts", "build.gradle")

        /** How often an open catalogue asks the client again. The client decides whether to go online for it. */
        private const val RECHECK_MS = 5 * 60 * 1000L

        fun getInstance(project: Project): VersionLookup = project.service()
    }
}
