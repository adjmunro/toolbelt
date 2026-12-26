package nz.adjmunro.toolbelt.gradlemodel

import com.intellij.openapi.externalSystem.model.DataNode
import com.intellij.openapi.externalSystem.model.ProjectKeys
import com.intellij.openapi.externalSystem.model.project.ExternalSystemSourceType
import com.intellij.openapi.externalSystem.model.project.ModuleData
import com.intellij.openapi.externalSystem.model.project.ModuleDependencyData
import com.intellij.openapi.externalSystem.service.project.ProjectDataManager
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.DependencyScope
import com.intellij.openapi.util.ModificationTracker
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import nz.adjmunro.toolbelt.gradlemodel.script.Part
import nz.adjmunro.toolbelt.gradlemodel.script.partNamed
import org.jetbrains.plugins.gradle.model.data.GradleSourceSetData
import org.jetbrains.plugins.gradle.util.GradleConstants
import org.jetbrains.plugins.gradle.util.gradleIdentityPathOrNull
import org.jetbrains.plugins.gradle.util.gradlePathOrNull
import java.util.EnumSet

/** A build as the last sync that worked left it. */
data class SyncedBuild(
    val root: String,
    val mainRoot: String,
    /** Directory by project path. */
    val projects: Map<String, String>,
    val syncedAt: Long,
    /** What the root project is called, if the model says. */
    val name: String?,
    /** What Gradle puts before the path of each of its projects, such as `:build-logic`. Empty for the main build. */
    val prefix: String,
    /** Whether a sync has failed since. */
    val isStale: Boolean,
) {
    /** Whether [file] has been changed since, saved or not. */
    fun isOlderThan(file: VirtualFile): Boolean =
        file.timeStamp > syncedAt || FileDocumentManager.getInstance().isFileModified(file)
}

private class SyncedModule(val build: String, val path: String, val dir: String, val name: String)

/**
 * The builds in the IDE's synced Gradle model. The IDE keeps the last good one after a sync that failed, and so does
 * this, marked as stale. A project that has never synced contributes nothing.
 */
fun syncedBuilds(project: Project): List<SyncedBuild> =
    CachedValuesManager.getManager(project).getCachedValue(project) {
        CachedValueProvider.Result.create(readSyncedBuilds(project), syncTracker(project))
    }

private fun readSyncedBuilds(project: Project): List<SyncedBuild> = gradleData(project).flatMap { info ->
    val structure = info.externalProjectStructure
    if (structure == null || info.lastSuccessfulImportTimestamp <= 0) return@flatMap emptyList()
    val mainRoot = structure.data.linkedExternalProjectPath
    ExternalSystemApiUtil.findAll(structure, ProjectKeys.MODULE)
        .mapNotNull { node ->
            val path = node.data.gradlePathOrNull ?: return@mapNotNull null
            val identity = node.data.gradleIdentityPathOrNull ?: path
            // `:included:a` with path `:a` belongs to the included build `:included`.
            SyncedModule(identity.removeSuffix(path), path, node.data.linkedExternalProjectPath, node.data.externalName)
        }
        .groupBy { it.build }
        .mapNotNull { (prefix, modules) ->
            val root = modules.firstOrNull { it.path == ":" } ?: return@mapNotNull null
            // A name with a colon in it is the IDE's own, not Gradle's.
            val name = root.name.takeUnless { it.isBlank() || ':' in it }
            SyncedBuild(
                root.dir, mainRoot, modules.associate { it.path to it.dir }, info.lastSuccessfulImportTimestamp, name, prefix,
                isStale = info.lastSuccessfulImportTimestamp < info.lastImportTimestamp,
            )
        }
}

/** A project of a build, by the real path of the build's folder. */
internal data class ProjectKey(val root: String, val path: String)

/** Some of the code of a project. */
internal data class CodePart(val project: ProjectKey, val part: Part)

internal data class Link(val from: CodePart, val to: CodePart)

/** Which classpath of a project another one is on, as far as the synced model can be trusted to say. */
internal enum class Classpath {
    /** Its code can use the other one. So it asks for it itself, or gets it from a module that passes it on. */
    COMPILE,

    /** It is only there when the code runs, and then it can have come from anywhere. */
    RUNTIME,
    UNKNOWN,
}

/**
 * What the code of each project can use from the others. The IDE has everything on the classpath, so what comes through
 * another project is there too. A big project has a great many of these, and they only change with a sync.
 */
internal class SyncedDependencies(
    /** By which classpaths of its source sets say so. */
    val links: Map<Link, Set<Classpath>>,
    /** What each source set of a project is for, by its name. */
    val sourceSets: Map<ProjectKey, Map<String, Part>>,
) {
    /** What the code of each project can use itself. */
    val onCompile: Map<CodePart, List<CodePart>> = links.entries.filter { Classpath.COMPILE in it.value }.groupBy({ it.key.from }, { it.key.to })
}

/** By the linked build it was synced with. */
internal fun syncedDependencies(project: Project): Map<String, SyncedDependencies> =
    CachedValuesManager.getManager(project).getCachedValue(project) {
        CachedValueProvider.Result.create(readSyncedDependencies(project), syncTracker(project))
    }

private fun readSyncedDependencies(project: Project): Map<String, SyncedDependencies> = gradleData(project).mapNotNull { info ->
    val structure = info.externalProjectStructure ?: return@mapNotNull null
    val modules = ExternalSystemApiUtil.findAll(structure, ProjectKeys.MODULE)
    fun prefixOf(module: ModuleData) = module.gradlePathOrNull?.let { path -> (module.gradleIdentityPathOrNull ?: path).removeSuffix(path) }
    val roots = modules.filter { it.data.gradlePathOrNull == ":" }.associate { prefixOf(it.data) to realPathOf(it.data.linkedExternalProjectPath) }

    // The IDE has a module for each source set too, and those are what the dependencies are between.
    val parts = LinkedHashMap<DataNode<out ModuleData>, CodePart>()
    val sourceSets = HashMap<ProjectKey, Map<String, Part>>()
    for (module in modules) {
        val key = ProjectKey(roots[prefixOf(module.data)] ?: continue, module.data.gradlePathOrNull ?: continue)
        parts[module] = CodePart(key, Part.MAIN)
        val own = ExternalSystemApiUtil.findAll(module, GradleSourceSetData.KEY)
        for (sourceSet in own) parts[sourceSet] = CodePart(key, partOf(sourceSet))
        sourceSets[key] = own.associate { it.data.sourceSetName to parts.getValue(it).part }
    }
    val byId = parts.entries.associate { (node, part) -> node.data.id to part }
    val links = LinkedHashMap<Link, EnumSet<Classpath>>()
    for ((node, part) in parts) {
        ProgressManager.checkCanceled()
        val used = ExternalSystemApiUtil.findAll(node, ProjectKeys.MODULE_DEPENDENCY).map { it.data }
        val tellsCompile = tellsCompileClasspath(node, sourceSets[part.project].orEmpty(), used)
        for (dependency in used) {
            val to = byId[dependency.target.id] ?: continue
            if (to.project == part.project) continue
            // Without a module for each source set, only the scope tells the tests apart.
            val from = if (dependency.scope == DependencyScope.TEST && part.part == Part.MAIN) part.copy(part = Part.TEST) else part
            val classpath = if (!tellsCompile) Classpath.UNKNOWN else if (dependency.scope == DependencyScope.RUNTIME) Classpath.RUNTIME else Classpath.COMPILE
            links.getOrPut(Link(from, to)) { EnumSet.noneOf(Classpath::class.java) } += classpath
        }
    }
    structure.data.linkedExternalProjectPath to SyncedDependencies(links, sourceSets)
}.toMap()

private fun realPathOf(path: String): String = LocalFileSystem.getInstance().findFileByPath(FileUtil.toSystemIndependentName(path))?.realPath ?: path

/**
 * Whether the scopes of what [node] uses say what is on its compile classpath. I looked at what a sync leaves behind for each
 * kind of module. For the JVM they do. An Android module only has its compile classpath, for tests with the test scope. In a
 * multiplatform module the native and Android parts have what others only use inside themselves as well, and as compile
 * scope. Only the common parts are right there, and those not if they were read as the only platform there is.
 */
private fun tellsCompileClasspath(node: DataNode<out ModuleData>, siblings: Map<String, Part>, used: List<ModuleDependencyData>): Boolean {
    if (node.data !is GradleSourceSetData) return false
    if (COMMON_MAIN !in siblings) return true
    return node.data.sourceSetName in COMMON && used.all { it.target.sourceSetName in COMMON }
}

private const val COMMON_MAIN = "commonMain"
private val COMMON = setOf(COMMON_MAIN, "commonTest")

/** The last part of an ID such as `:core:model:commonMain`. */
private val ModuleData.sourceSetName: String get() = id.substringAfterLast(':')

/** A test suite can have any name, but the IDE knows its folders are for tests. */
private fun partOf(sourceSet: DataNode<GradleSourceSetData>): Part {
    val named = partNamed(sourceSet.data.sourceSetName)
    if (named != Part.MAIN) return named
    val roots = ExternalSystemApiUtil.findAll(sourceSet, ProjectKeys.CONTENT_ROOT).map { it.data }
    fun has(type: ExternalSystemSourceType) = roots.any { it.getPaths(type).isNotEmpty() }
    return if (has(ExternalSystemSourceType.TEST) && !has(ExternalSystemSourceType.SOURCE)) Part.TEST else Part.MAIN
}

private fun gradleData(project: Project) =
    ProjectDataManager.getInstance().getExternalProjectsData(project, GradleConstants.SYSTEM_ID)

/** Changes whenever a sync, successful or not, replaces the model. */
fun syncTracker(project: Project) = ModificationTracker {
    gradleData(project).fold(0L) { stamp, info ->
        31 * stamp + info.externalProjectPath.hashCode() + 17 * info.lastImportTimestamp +
            info.lastSuccessfulImportTimestamp
    }
}

/** In Gradle's order: with both in a folder, it takes the Groovy one and ignores the other. */
val SETTINGS_FILE_NAMES = listOf("settings.gradle", "settings.gradle.kts")

fun settingsFileIn(dir: VirtualFile): VirtualFile? = SETTINGS_FILE_NAMES.firstNotNullOfOrNull(dir::findChild)
