package nz.adjmunro.toolbelt.catalogs

import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.createSmartPointer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
        val due = Catalog.of(catalog).dependencies.filter { it.version?.isWorthLookingUp == true }.map(::query).distinct()
            .filter { query -> results[query].let { it == null || now - it.time > RECHECK_MS } }
        if (due.isEmpty() || !running.add(file)) return
        val pointer = catalog.createSmartPointer()
        scope.launch {
            try {
                val repositories = DeclaredRepositories.of(project, pointer)
                val changed = coroutineScope {
                    due.map { query ->
                        async {
                            // One odd entry must not cost the others their answers, nor be tried on every pass.
                            val published = try {
                                lookUp(query, repositories)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                LOG.warn("Looking up ${query.coordinate} failed: ${e.javaClass.name}")
                                null
                            }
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

    /** Goes through the declared repositories until one has it, one doesn't answer, or one is private. */
    private suspend fun lookUp(query: Query, repositories: DeclaredRepositories): Published? {
        val declared = if (query.isPlugin) repositories.plugins else repositories.dependencies
        for (repository in LookupPlan.of(query.coordinate, declared)) {
            if (repository.folder != null) {
                // Gradle would take it from this machine, so nobody else needs to hear about it.
                if (withContext(Dispatchers.IO) { repository.holds(query.coordinate) }) return null
                continue
            }
            val answer = client.versions(repository.url ?: return null, query.coordinate, ::isOnline)
            if (answer is Answer.Found) return Published(repository.url, answer.versions)
            if (answer != Answer.Missing || !repository.isPublic) return null
        }
        return null
    }

    /** Forgets what is known so the next look at an open catalogue starts again, for when the rules change. */
    fun reset() {
        results = ConcurrentHashMap()
    }

    /** A project from a stranger could name any server, so there are no requests before the user trusts it. */
    fun isOnline(): Boolean =
        !project.isDisposed && CatalogsSettings.isOn { it.network } && TrustedProjects.isProjectTrusted(project) &&
            !GradleSettings.getInstance(project).isOfflineWork

    private fun query(dependency: Dependency) = Query(dependency.coordinate, dependency is PluginEntry)

    companion object {
        private val LOG = logger<VersionLookup>()
        private val client get() = MavenClient.getInstance()

        /** How often an open catalogue asks the client again. The client decides whether to go online for it. */
        private const val RECHECK_MS = 5 * 60 * 1000L

        fun getInstance(project: Project): VersionLookup = project.service()
    }
}
