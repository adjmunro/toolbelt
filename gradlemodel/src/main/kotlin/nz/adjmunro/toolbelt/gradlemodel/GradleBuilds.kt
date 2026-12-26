package nz.adjmunro.toolbelt.gradlemodel

import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.util.concurrency.annotations.RequiresReadLock

/** A Gradle build: a linked project, or one that it includes, `buildSrc` among them. */
data class GradleBuild(
    /** Under the path the user opened, even if that leads through a symlink. */
    val root: VirtualFile,
    /** The linked build that this one is part of, or itself. */
    val main: VirtualFile,
    /** What Gradle calls the build inside [main], such as `:build-logic`. `:` for [main] itself. */
    val identityPath: String,
    /** What the root project is called. The folder has another name more often than not. */
    val name: String,
    val settings: VirtualFile?,
    /** Version catalogues that the settings script names. */
    val catalogs: List<VirtualFile>,
    /** Sorted by path, so the root project comes first. */
    val modules: List<GradleModule>,
) {
    val isMain: Boolean get() = root == main
}

/** A project of a build that has a folder. */
data class GradleModule(
    /** What the build itself calls it, such as `:app`. Another build can have one with the same path. */
    val path: String,
    /** The path that no other module of the same linked project has, such as `:build-logic:app`. */
    val identityPath: String,
    val directory: VirtualFile,
    val script: VirtualFile?,
)

/**
 * Every Gradle build of the project. Each linked one is followed by those it includes, in the order of their folders.
 *
 * They come from the last sync that worked and from the settings scripts as they are now. It needs neither an index nor
 * a sync, and never runs Gradle.
 */
@RequiresReadLock
fun gradleBuilds(project: Project): List<GradleBuild> = GradleModel.getInstance(project).builds()

/** One module that needs another. */
data class ModuleDependency(
    val from: GradleModule,
    val to: GradleModule,
    /** Only the tests of [from] need it, or what its tests share with those of others. */
    val isForTests: Boolean,
    /** Whether a build script says so as it is now. If not, only the last sync knows, as a plugin or some code added it. */
    val isDeclared: Boolean,
)

/** How modules depend on each other, as far as anyone knows. */
data class KnownDependencies(
    /** One entry at most for each pair. */
    val all: List<ModuleDependency>,
    /**
     * Whether something has been left out that the last sync knows. That is so if a script has changed since, and nobody
     * knows what it said then. So it could be what a plugin adds, or what someone has taken out of the script.
     */
    val isIncomplete: Boolean,
)

/**
 * How the modules of [builds] depend on each other. What only the last sync knows is in it too, unless the module can get
 * to it another way: the synced model doesn't tell what a module needs itself from what comes through another.
 *
 * Like [gradleBuilds], it needs neither an index nor a sync, and never runs Gradle.
 */
@RequiresReadLock
fun moduleDependencies(project: Project, builds: List<GradleBuild> = gradleBuilds(project)): KnownDependencies =
    ModuleDependencies.getInstance(project).read(builds)

/**
 * For as long as this runs, [moduleDependencies] knows what the scripts said at the last sync. So it can tell a dependency
 * that a plugin adds from one that someone has just taken out of a script. It reads the scripts now and after each sync.
 */
suspend fun rememberScripts(project: Project): Unit = ModuleDependencies.getInstance(project).remember()

/** The folder of each linked Gradle project, or of the project itself if that has a build no one has linked yet. */
@RequiresReadLock
fun linkedGradleRoots(project: Project): List<VirtualFile> = GradleModel.getInstance(project).linkedRoots()

/** By segment, so that `:a:b` comes before `:a-b`. */
internal val MODULE_ORDER: Comparator<String> = Comparator { first, second ->
    val (a, b) = first.trim(':').split(':') to second.trim(':').split(':')
    a.zip(b) { x, y -> naturally.compare(x, y) }.firstOrNull { it != 0 } ?: (a.size - b.size).takeIf { it != 0 } ?: first.compareTo(second)
}
