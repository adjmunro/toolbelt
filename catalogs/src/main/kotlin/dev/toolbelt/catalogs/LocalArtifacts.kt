package dev.toolbelt.catalogs

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.util.SystemProperties
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.jetbrains.plugins.gradle.settings.GradleSettings
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicReference
import kotlin.io.path.isDirectory
import kotlin.io.path.name

/** The artefacts in Gradle's download cache, for completion. Reads folder names only. */
@Service
internal class LocalArtifacts(private val scope: CoroutineScope) {
    @Volatile var versions: Map<Coordinate, Set<String>> = emptyMap()
        private set

    /** Overrides where to look. For tests. */
    @Volatile var folder: Path? = null

    private val job = AtomicReference<Job>()
    @Volatile private var readAt = 0L

    /** Reads the cache in the background, unless that was done lately. */
    fun refresh(project: Project): Job? {
        val now = System.currentTimeMillis()
        if (now - readAt < LIFETIME_MS || job.get()?.isActive == true) return job.get()
        readAt = now
        val files = folder ?: gradleHome(project).resolve("caches/modules-2/files-2.1")
        return scope.launch(Dispatchers.IO) {
            val found = HashMap<Coordinate, Set<String>>()
            for (group in children(files)) {
                ensureActive()
                for (artefact in children(group)) {
                    found[Coordinate(group.name, artefact.name)] = children(artefact).mapTo(HashSet()) { it.name }
                }
            }
            versions = found
        }.also(job::set)
    }

    fun forget() {
        versions = emptyMap()
        readAt = 0
    }

    private fun gradleHome(project: Project): Path {
        val configured = GradleSettings.getInstance(project).serviceDirectoryPath ?: System.getenv("GRADLE_USER_HOME")
        return if (configured.isNullOrBlank()) Path.of(SystemProperties.getUserHome(), ".gradle") else Path.of(configured)
    }

    private fun children(folder: Path): List<Path> = try {
        if (!folder.isDirectory()) emptyList() else Files.newDirectoryStream(folder).use { paths -> paths.filter { it.isDirectory() } }
    } catch (e: IOException) {
        logger<LocalArtifacts>().debug("Can't list $folder", e)
        emptyList()
    }

    companion object {
        private const val LIFETIME_MS = 10 * 60 * 1000L
        fun getInstance(): LocalArtifacts = service()
    }
}
