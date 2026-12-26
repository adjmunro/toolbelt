package nz.adjmunro.toolbelt.modulemap

import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.util.concurrency.annotations.RequiresReadLock
import nz.adjmunro.toolbelt.gradlemodel.GradleBuild
import nz.adjmunro.toolbelt.gradlemodel.GradleModule
import nz.adjmunro.toolbelt.gradlemodel.gradleBuilds
import nz.adjmunro.toolbelt.gradlemodel.moduleDependencies

/** A module as the map shows it. */
internal data class MapModule(
    /** Finds it again after an update. */
    val key: String,
    val label: String,
    /** The path that the main build knows it by. */
    val path: String,
    /** The first part of [path]. Modules that share it have the same tint. Null for a root project. */
    val group: String?,
    val script: VirtualFile?,
    /** Where [script] is, or the folder if there is none. */
    val place: String,
    /** Whether it is only worth showing if something connects to it. */
    val isOptional: Boolean,
)

/** From one module to another, by their place in the list. */
internal data class MapArrow(val from: Int, val to: Int, val isForTests: Boolean, val isDeclared: Boolean)

/** The modules of every build, and how they depend on each other. */
internal data class ModuleMap(
    val modules: List<MapModule>,
    val arrows: List<MapArrow>,
    /** Whether arrows are missing until the next sync, as nobody knows if a plugin adds them. */
    val isIncomplete: Boolean = false,
)

/** What is left of a map with the options that are on. All have the numbers of the whole map. */
internal data class ShownMap(
    val modules: List<Int>,
    val arrows: List<MapArrow>,
    /** Those at the end of [modules] that are only here because someone's tests need them, or theirs need someone. */
    val onlyForTests: Int,
)

@RequiresReadLock
internal fun readModuleMap(project: Project): ModuleMap {
    val builds = gradleBuilds(project)
    val hasSeveral = builds.count { it.isMain } > 1
    val nameOfMain = builds.filter { it.isMain }.associate { it.root to it.name }
    val base = project.basePath?.let { path -> builds.firstOrNull()?.root?.fileSystem?.findFileByPath(path) }
    val numbers = HashMap<GradleModule, Int>()
    val modules = ArrayList<MapModule>()
    for (build in builds) for (module in build.modules) {
        numbers[module] = modules.size
        val isMainRoot = module.identityPath == ":"
        val file = module.script ?: module.directory
        modules += MapModule(
            key = "${build.main.path}|${module.identityPath}",
            // Two linked projects can both have an `:app`.
            label = if (isMainRoot) build.name else if (hasSeveral) nameOfMain[build.main].orEmpty() + module.identityPath else module.identityPath,
            path = module.identityPath,
            group = if (isMainRoot) null else module.identityPath.trim(':').substringBefore(':'),
            script = module.script,
            place = base?.let { VfsUtilCore.getRelativePath(file, it) } ?: file.presentableUrl,
            isOptional = isMainRoot || isOnlyThereForOthers(build, module),
        )
    }
    val dependencies = moduleDependencies(project, builds)
    val arrows = dependencies.all.mapNotNull { dependency ->
        MapArrow(numbers[dependency.from] ?: return@mapNotNull null, numbers[dependency.to] ?: return@mapNotNull null, dependency.isForTests, dependency.isDeclared)
    }
    return ModuleMap(modules, arrows, dependencies.isIncomplete)
}

/** `:feature`, which Gradle makes for `:feature:login`, and the root of an included build that has modules. */
private fun isOnlyThereForOthers(build: GradleBuild, module: GradleModule): Boolean {
    if (module.path == ":") return build.modules.size > 1
    return module.script == null && build.modules.any { it.path.startsWith(module.path + ":") }
}

/**
 * The part of the map to show. With [around], only that module, everything it depends on and everything that depends on
 * it, near or far.
 */
internal fun ModuleMap.shown(withTests: Boolean, around: Int? = null): ShownMap {
    var shownArrows = if (withTests) arrows else arrows.filterNot { it.isForTests }
    val kept = if (around == null) modules.indices.toSet() else connectedTo(around, shownArrows)
    shownArrows = shownArrows.filter { it.from in kept && it.to in kept }
    // Anything that is only here for its tests goes last, so that switching those on moves nothing else.
    val byCode = shownArrows.filterNot { it.isForTests }.flatMapTo(HashSet()) { listOf(it.from, it.to) }
    val byTests = shownArrows.flatMapTo(HashSet()) { listOf(it.from, it.to) } - byCode
    val (optional, always) = kept.sorted().partition { modules[it].isOptional && it !in byCode && it != around }
    val onlyForTests = optional.filter { it in byTests }
    return ShownMap(always + onlyForTests, shownArrows, onlyForTests.size)
}

/** Someone's tests are needed by no one, so an arrow for tests can only be the first step from [start], or the last one to it. */
private fun connectedTo(start: Int, arrows: List<MapArrow>): Set<Int> {
    fun follow(first: Collection<Int>, next: Map<Int, List<Int>>): Set<Int> {
        val found = LinkedHashSet<Int>()
        val open = ArrayDeque(first)
        while (open.isNotEmpty()) {
            val node = open.removeFirst()
            if (found.add(node)) open += next[node].orEmpty()
        }
        return found
    }
    val (forTests, forCode) = arrows.partition { it.isForTests }
    val needs = follow(listOf(start) + forTests.filter { it.from == start }.map { it.to }, forCode.groupBy({ it.from }, { it.to }))
    val users = follow(listOf(start), forCode.groupBy({ it.to }, { it.from }))
    return needs + users + forTests.filter { it.to in users }.map { it.from }
}
