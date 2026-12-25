package nz.adjmunro.toolbelt.catalogs

import com.intellij.openapi.project.Project
import com.intellij.util.SystemProperties
import org.jetbrains.plugins.gradle.settings.GradleSettings
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.isDirectory
import kotlin.io.path.readText

/** Where `mavenLocal()` is on this machine. */
internal object LocalMaven {
    /** Overrides Maven's own folder. For tests. */
    @Volatile var home: Path? = null

    /** Null if Maven's settings move it, which they can do in ways only Maven can work out. */
    val folder: Path?
        get() {
            val home = home ?: Path.of(SystemProperties.getUserHome(), ".m2")
            val settings = home.resolve("settings.xml")
            val isMoved = try {
                Files.exists(settings) && "localRepository" in settings.readText()
            } catch (_: IOException) {
                true
            }
            return if (isMoved) null else home.resolve("repository")
        }
}

/** Gradle's folder in the user's home. Only ever read. */
internal object GradleHome {
    /** Overrides where to look. For tests, which must not depend on the developer's own. */
    @Volatile var folder: Path? = null

    fun of(project: Project): Path {
        folder?.let { return it }
        val configured = GradleSettings.getInstance(project).serviceDirectoryPath ?: System.getenv("GRADLE_USER_HOME")
        return if (configured.isNullOrBlank()) Path.of(SystemProperties.getUserHome(), ".gradle") else Path.of(configured)
    }

    /** Whether an init script on this machine may add repositories to every build. */
    fun hasRepositoriesOfItsOwn(project: Project): Boolean {
        val home = of(project)
        return try {
            val more = home.resolve("init.d").takeIf { it.isDirectory() }
                ?.let { folder -> Files.newDirectoryStream(folder).use { it.toList() } }.orEmpty()
            (listOf("init.gradle", "init.gradle.kts").map(home::resolve).filter { Files.exists(it) } +
                more.filter { it.extension == "gradle" || it.extension == "kts" })
                .any { RepositoryScripts.mayDeclareRepositories(it.readText()) }
        } catch (_: IOException) {
            true
        }
    }
}
