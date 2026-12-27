package nz.adjmunro.toolbelt.catalogs

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskId
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.module.ModuleUtilCore
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.util.concurrency.annotations.RequiresReadLock
import nz.adjmunro.toolbelt.gradlemodel.GradleBuild
import nz.adjmunro.toolbelt.gradlemodel.gradleBuilds
import org.jetbrains.plugins.gradle.model.ExternalProject
import org.jetbrains.plugins.gradle.service.project.data.ExternalProjectDataCache
import org.jetbrains.plugins.gradle.settings.GradleExtensionsSettings
import org.jetbrains.plugins.gradle.settings.GradleSettings
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap

/** A project or a library as a report names it: `:core:tide`, or `com.squareup.okio:okio`. */
internal data class DependencyId(val name: String, val onFixtures: Boolean = false) {
    val isProject: Boolean get() = name.startsWith(":")
    override fun toString() = if (onFixtures) "$name (test fixtures)" else name
}

/** Something that the Dependency Analysis plugin would change in the dependencies of a module. */
internal data class Advice(
    val dependency: DependencyId,
    /** Only libraries have one. */
    val version: String?,
    /** The configuration that has it now. Null if it isn't declared. */
    val from: String?,
    /** The one that should have it. Null if nothing uses it. */
    val to: String?,
)

/** What the plugin found in one module, as it is in its `final-advice.json`. Versions 1.33 to 3.21 write the same. */
internal data class DependencyReport(val projectPath: String, val advice: List<Advice>) {
    companion object {
        /** Null if it isn't the JSON we know, as half a report could be worse than none. */
        fun parse(text: String): DependencyReport? {
            val root = try {
                JsonParser.parseString(text) as? JsonObject
            } catch (_: JsonParseException) {
                null
            } ?: return null
            val path = root.string("projectPath")?.takeIf { it.startsWith(":") } ?: return null
            val advice = root["dependencyAdvice"]?.takeIf { it.isJsonArray }?.asJsonArray ?: return null
            return DependencyReport(path, advice.flatMap { read(it) ?: return null })
        }

        /** Null for anything unknown, and empty for what is known but can't be found in a script. */
        private fun read(element: JsonElement): List<Advice>? {
            val advice = element as? JsonObject ?: return null
            val coordinates = advice["coordinates"] as? JsonObject ?: return null
            val name = coordinates.string("identifier") ?: return null
            val from = advice.string("fromConfiguration")
            val to = advice.string("toConfiguration")
            if (from == null && to == null) return null
            // The others are files and Gradle's own API.
            if ((coordinates.string("type") ?: return null) !in setOf("project", "module", "included_build")) return emptyList()

            val special = ((coordinates["gradleVariantIdentification"] as? JsonObject)?.get("capabilities")?.takeIf { it.isJsonArray }?.asJsonArray)
                ?.mapNotNull { it.string() }.orEmpty()
                .filterNot { it.substringAfterLast(':') == name.substringAfterLast(':') }
            val onFixtures = special.isNotEmpty() && special.all { it.endsWith("-test-fixtures") }
            if (special.isNotEmpty() && !onFixtures) return emptyList()
            return listOf(Advice(DependencyId(name, onFixtures), coordinates.string("resolvedVersion"), from, to))
        }

        private fun JsonObject.string(name: String): String? = this[name]?.string()
        private fun JsonElement.string(): String? = takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
    }
}

/** A report that describes a build script as it is now. */
internal class CurrentReport(
    val report: DependencyReport,
    /** When the plugin last looked, as far as we know. */
    val time: Long,
    /** The build that the module belongs to. */
    val build: GradleBuild,
)

/** Finds the reports that the Dependency Analysis plugin has written. Never runs Gradle. */
@Service(Service.Level.PROJECT)
internal class DependencyReports(private val project: Project) {
    private class Parsed(val writtenAt: Long, val report: DependencyReport?)

    private val parsed = ConcurrentHashMap<Path, Parsed>()

    /** A run of Gradle in the IDE that hasn't ended. */
    private class Run(val startedAt: Long) {
        /** The modules whose report is ready, by what Gradle calls them in the whole build: `:pier:deck`. */
        val modules: MutableSet<String> = ConcurrentHashMap.newKeySet()
    }

    private val runs = ConcurrentHashMap<ExternalSystemTaskId, Run>()

    private class Look(val startedAt: Long, val endedAt: Long)

    /** The last run that looked at a module, by the module's folder. */
    private val looks = ConcurrentHashMap<String, Look>()

    /** How old the report was when the script was last highlighted. */
    private val seen = ConcurrentHashMap<String, Long>()

    /** Null if there is none, or if the script has changed since. */
    @RequiresReadLock
    fun currentFor(script: VirtualFile): CurrentReport? {
        if (!isBuildScript(script)) return null
        val folder = script.parent ?: return null
        val time = timeOf(folder)
        seen[script.path] = time ?: 0
        if (time == null || script.timeStamp > time || FileDocumentManager.getInstance().isFileModified(script)) return null
        if (hasPluginSinceSync(script) == false) return null
        val report = read(fileFor(folder) ?: return null) ?: return null
        val build = gradleBuilds(project).firstOrNull { build -> build.modules.any { it.script == script } } ?: return null
        return CurrentReport(report, time, build)
    }

    /** Whether the module of [script] has the plugin, as far as anyone knows. */
    @RequiresReadLock
    fun hasPlugin(script: VirtualFile): Boolean =
        isBuildScript(script) && (hasPluginSinceSync(script) ?: (script.parent?.let(::timeOf) != null))

    /** Null before a sync. */
    private fun hasPluginSinceSync(script: VirtualFile): Boolean? {
        val module = ModuleUtilCore.findModuleForFile(script, project) ?: return null
        return GradleExtensionsSettings.getInstance(project).getExtensionsFor(module)?.let { EXTENSION in it.extensions }
    }

    fun runStarted(id: ExternalSystemTaskId) {
        runs[id] = Run(System.currentTimeMillis())
    }

    /** [module] has a report about what it was like since the run started. */
    fun reportReady(id: ExternalSystemTaskId, module: String) {
        runs[id]?.modules?.add(module)
    }

    /** [startedIn] is the folder of any module, not always the one at the top. Not to be called on the EDT. */
    fun runEnded(id: ExternalSystemTaskId, startedIn: String) {
        val run = runs[id] ?: return
        try {
            if (run.modules.isNotEmpty()) {
                val look = Look(run.startedAt, System.currentTimeMillis())
                ReadAction.nonBlocking<List<String>> { foldersOf(run.modules, startedIn) }.executeSynchronously().forEach { looks[it] = look }
            }
        } finally {
            runs.remove(id)
        }
        refresh()
    }

    /** The folders of [modules], as Gradle calls them when it starts in the folder [startedIn]. */
    private fun foldersOf(modules: Set<String>, startedIn: String): List<String> {
        val builds = gradleBuilds(project)
        val build = builds.firstOrNull { build ->
            build.modules.any { FileUtil.pathsEqual(it.directory.path, startedIn) || it.directory.canonicalPath == startedIn }
        } ?: return emptyList()
        val found = if (build.isMain) builds.filter { it.main == build.main }.flatMap { it.modules }.filter { it.identityPath in modules }
        // Started in there, an included build is the whole build.
        else build.modules.filter { it.path in modules }
        return found.map { it.directory.path }
    }

    /** Highlights the open scripts again if any of them has another report than before. */
    fun refresh() {
        val scripts = FileEditorManager.getInstance(project).openFiles.filter(::isBuildScript)
        if (scripts.any { script -> (script.parent?.let(::timeOf) ?: 0) != (seen[script.path] ?: 0) }) refreshOpenEditors(project)
    }

    /**
     * What the module was like when is what its report is about. That is when Gradle started, as someone can change the
     * script while it runs. It also doesn't write a report again that would say the same, so the file can be older.
     */
    private fun timeOf(folder: VirtualFile): Long? {
        val writtenAt = fileFor(folder)?.let(::writtenAt) ?: return null
        looks[folder.path]?.takeIf { writtenAt <= it.endedAt }?.let { return it.startedAt }
        // A run that hasn't ended may have written it. One outside the IDE doesn't say when it started.
        return runs.values.map { it.startedAt }.filter { it <= writtenAt }.minOrNull() ?: writtenAt
    }

    private fun writtenAt(file: Path): Long? = try {
        Files.getLastModifiedTime(file).toMillis()
    } catch (_: IOException) {
        null
    }

    private fun read(file: Path): DependencyReport? {
        val writtenAt = writtenAt(file) ?: return null
        parsed[file]?.takeIf { it.writtenAt == writtenAt }?.let { return it.report }
        val report = try {
            DependencyReport.parse(Files.readString(file))
        } catch (_: IOException) {
            null
        }
        parsed[file] = Parsed(writtenAt, report)
        return report
    }

    private fun fileFor(folder: VirtualFile): Path? {
        val build = buildFolder(folder.path) ?: folder.fileSystem.getNioPath(folder)?.resolve("build") ?: return null
        return build.resolve(REPORT)
    }

    /** Where Gradle puts what it makes for the module in [folder], if the last sync knows. A script can choose another place. */
    private fun buildFolder(folder: String): Path? {
        val roots = GradleSettings.getInstance(project).linkedProjectsSettings
            .mapNotNull { ExternalProjectDataCache.getInstance(project).getRootExternalProject(it.externalProjectPath) }
        fun find(module: ExternalProject): ExternalProject? =
            if (FileUtil.pathsEqual(module.projectDir.path, folder)) module else module.childProjects.values.firstNotNullOfOrNull(::find)
        return roots.firstNotNullOfOrNull(::find)?.buildDir?.toPath()
    }

    companion object {
        private const val REPORT = "reports/dependency-analysis/final-advice.json"

        /** What the plugin adds to every project it looks at. */
        private const val EXTENSION = "dependencyAnalysis"

        fun getInstance(project: Project): DependencyReports = project.service()

        private fun isBuildScript(file: VirtualFile): Boolean =
            (file.name.endsWith(".gradle") || file.name.endsWith(".gradle.kts")) && !file.name.startsWith("settings.gradle")
    }
}
