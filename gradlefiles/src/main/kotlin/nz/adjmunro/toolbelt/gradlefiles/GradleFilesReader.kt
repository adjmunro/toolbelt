package nz.adjmunro.toolbelt.gradlefiles

import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.util.text.NaturalComparator
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiManager
import com.intellij.util.concurrency.annotations.RequiresReadLock
import nz.adjmunro.toolbelt.gradlefiles.GradleFile.Kind
import nz.adjmunro.toolbelt.gradlemodel.BuildView
import nz.adjmunro.toolbelt.gradlemodel.ProjectEntry
import nz.adjmunro.toolbelt.gradlemodel.SETTINGS_FILE_NAMES
import nz.adjmunro.toolbelt.gradlemodel.buildView
import nz.adjmunro.toolbelt.gradlemodel.moduleDirectories
import nz.adjmunro.toolbelt.gradlemodel.settingsFileIn
import nz.adjmunro.toolbelt.gradlemodel.syncedBuilds
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.plugins.gradle.settings.GradleSettings
import java.util.concurrent.ConcurrentHashMap

/**
 * Finds the Gradle files of a project. It uses no index, so it works while the IDE is indexing, and nothing from Gradle
 * but the last sync, so it works before the first one.
 */
internal class GradleFilesReader(private val project: Project) {
    /**
     * What each settings script has declared since the last sync. A module that the synced model has and the script
     * doesn't may come from a plugin or from code we can't read. If the script did have it, someone has removed it.
     */
    private val declared = ConcurrentHashMap<String, Set<String>>()

    /** The folder of each linked Gradle project, or of the project itself if that has a build no one has linked yet. */
    @RequiresReadLock
    fun linkedRoots(): List<VirtualFile> {
        val base = project.basePath
        val linked = GradleSettings.getInstance(project).linkedProjectsSettings.mapNotNull { it.externalProjectPath }
            .distinct().sortedWith(compareBy<String> { !FileUtil.pathsEqual(it, base) }.thenBy(NaturalComparator.INSTANCE) { it })
            .mapNotNull(::directory)
        return linked.ifEmpty { listOfNotNull(base?.let(::directory)?.takeIf { settingsFileIn(it) != null || rootScriptIn(it) != null }) }
    }

    @RequiresReadLock
    fun read(): List<GradleBuild> {
        val builds = LinkedHashMap<VirtualFile, FoundBuild>()
        for (main in linkedRoots()) {
            for (root in buildRootsOf(main)) if (root !in builds) builds[root] = FoundBuild(buildView(project, root) ?: continue, main)
        }
        val claimed = HashSet<VirtualFile>()
        fun claim(files: List<GradleFile>) = files.filter { claimed.add(it.file) }
        // Each round in full before the next, so that a file goes to the build that has the best claim to it.
        for (build in builds.values) build.files += claim(wholeBuildFiles(build.view))
        val moduleDirs = builds.values.flatMapTo(HashSet()) { found -> found.view.projects.values.map { it.dir } }
        for (build in builds.values) build.files += claim(modules(build.view, moduleDirs))
        for (build in builds.values) build.files += claim(precompiledPlugins(build))
        addAppliedScripts(builds, claimed)

        return builds.values.filter { it.files.isNotEmpty() }.map { build ->
            val name = nameOf(build)
            GradleBuild(build.view.root, name, placeOf(build).takeIf { it != name && it != "." }, build.files)
        }
    }

    private class FoundBuild(
        val view: BuildView,
        /** The build that includes this one, or itself. */
        val main: VirtualFile,
    ) {
        val files = ArrayList<GradleFile>()
        val isMain: Boolean get() = view.root == main
    }

    /** [main] and every build it includes, directly or not. */
    private fun buildRootsOf(main: VirtualFile): List<VirtualFile> {
        val found = LinkedHashSet<VirtualFile>()
        val removed = HashSet<VirtualFile>()
        fun visit(root: VirtualFile) {
            ProgressManager.checkCanceled()
            if (!found.add(root)) return
            val view = buildView(project, root) ?: return
            removedSinceSync(view).filter(FileUtil::isAbsolute).mapNotNullTo(removed, ::directory)
            includedBuilds(view).mapNotNull(::directory).forEach(::visit)
            root.findChild("buildSrc")?.takeIf(::isBuildSrc)?.let(::visit)
        }
        visit(main)
        for (build in syncedBuilds(project)) {
            if (FileUtil.pathsEqual(build.mainRoot, main.path)) directory(build.root)?.takeIf { it !in removed }?.let(::visit)
        }
        // The same order whether or not there has been a sync.
        return listOf(main) + (found - main).sortedWith(compareBy(NaturalComparator.INSTANCE) { pathFrom(main, it) })
    }

    /** Gradle takes no notice of an empty one. */
    private fun isBuildSrc(dir: VirtualFile): Boolean =
        dir.isDirectory && (settingsFileIn(dir) != null || rootScriptIn(dir) != null || dir.findChild("src") != null)

    private fun includedBuilds(view: BuildView): List<String> = view.settings?.includedBuilds.orEmpty().map { inRoot(view, it) }

    private fun inRoot(view: BuildView, path: String): String =
        FileUtil.toCanonicalPath(if (FileUtil.isAbsolute(path)) path else "${view.root.path}/$path", '/')

    /** Module paths, and folders of included builds, that the settings script had at the last sync and has no longer. */
    private fun removedSinceSync(view: BuildView): Set<String> {
        val now = view.settings?.paths.orEmpty() + includedBuilds(view)
        if (!view.isAheadOfSync) {
            declared[view.root.path] = now
            return emptySet()
        }
        return declared.merge(view.root.path, now) { before, more -> before + more }.orEmpty() - now
    }

    private fun wholeBuildFiles(view: BuildView): List<GradleFile> {
        val root = view.root
        val gradle = root.findChild("gradle")
        val script = view.projects[":"]?.let { scriptOf(view, ":", it) }
        val catalogs = gradle?.children.orEmpty().filter { it.name.endsWith(".versions.toml") }
            // The default one first.
            .sortedWith(compareBy<VirtualFile> { it.name != "libs.versions.toml" }.thenBy(NaturalComparator.INSTANCE) { it.name })
        val named = view.settings?.catalogs.orEmpty().mapNotNull { root.fileSystem.findFileByPath(inRoot(view, it)) }
        val files = listOf(settingsFileIn(root)) + (catalogs + named).distinct() + script + listOf(
            "gradle.properties",
            "local.properties",
            "gradle/wrapper/gradle-wrapper.properties",
            "gradle/gradle-daemon-jvm.properties",
        ).map(root::findFileByRelativePath)
        return files.filterNotNull().filterNot { it.isDirectory }.map { file ->
            // Without a colon, as `:name` would be the path of a module, and there may be one.
            if (file == script) GradleFile(file, projectName(view), "root  ${file.name}", Kind.BUILD, ":") else named(file, root, Kind.BUILD)
        }
    }

    private fun named(file: VirtualFile, root: VirtualFile, kind: Kind) =
        GradleFile(file, file.name, file.parent?.let { pathFrom(root, it) }?.takeIf { it != "." }, kind)

    private fun modules(view: BuildView, moduleDirs: Set<String>): List<GradleFile> {
        val projects = HashMap(view.projects)
        projects -= removedSinceSync(view) + ":"
        if (view.settings?.hidesIncludes == true && view.isAheadOfSync) {
            // Until Gradle can say what the script includes, a folder with a build script is the best guess.
            for (dir in moduleDirectories(view.root, depth = 8)) {
                if (dir.path in moduleDirs || isGenerated(view, dir)) continue
                projects[":" + pathFrom(view.root, dir).replace('/', ':')] = ProjectEntry(dir.path)
            }
        }
        return projects.toSortedMap(MODULE_ORDER).mapNotNull { (path, entry) ->
            ProgressManager.checkCanceled()
            scriptOf(view, path, entry)?.let { GradleFile(it, path, it.name, Kind.MODULE, path) }
        }
    }

    private fun scriptOf(view: BuildView, path: String, entry: ProjectEntry): VirtualFile? {
        view.buildScriptOf(entry)?.let { return it }
        if (view.settings?.computesBuildFileNames != true) return null
        // The names are worked out in code. They usually have the project's name in them.
        val scripts = view.directoryOf(entry)?.children.orEmpty()
            .filter { !it.isDirectory && isGradleScript(it.name) && it.name !in SETTINGS_FILE_NAMES }
        val name = path.substringAfterLast(':')
        return scripts.firstOrNull { it.name.removeSuffix(".kts").removeSuffix(".gradle") == name } ?: scripts.singleOrNull()
    }

    private fun precompiledPlugins(build: FoundBuild): List<GradleFile> = build.view.projects.values.flatMap { entry ->
        val main = build.view.directoryOf(entry)?.findFileByRelativePath("src/main") ?: return@flatMap emptyList()
        // An included build is mostly there for its plugins. In a big main build, only look where there can be some.
        if (build.isMain && !mayHavePlugins(build.view, entry)) return@flatMap emptyList()
        listOf("kotlin", "groovy", "java").mapNotNull(main::findChild).flatMap(::scriptsUnder)
            .map { GradleFile(it, pluginId(it), it.name, Kind.PLUGIN) }
    }.sortedWith(compareBy(NaturalComparator.INSTANCE) { it.label })

    private fun mayHavePlugins(view: BuildView, entry: ProjectEntry): Boolean {
        val script = view.buildScriptOf(entry)?.let(PsiManager.getInstance(project)::findFile) ?: return false
        return PLUGIN_PLUGINS.any { it in script.viewProvider.contents }
    }

    private fun scriptsUnder(dir: VirtualFile): List<VirtualFile> = buildList {
        VfsUtilCore.iterateChildrenRecursively(dir, null) { file ->
            ProgressManager.checkCanceled()
            if (!file.isDirectory && isGradleScript(file.name)) add(file)
            true
        }
    }

    /** As Gradle does it: the file name, after the package if a Kotlin script declares one. */
    private fun pluginId(file: VirtualFile): String {
        val name = PLUGIN_SUFFIXES.fold(file.name) { name, suffix -> name.removeSuffix(suffix) }
        val script = PsiManager.getInstance(project).findFile(file) as? KtFile
        val packageName = script?.packageFqName?.takeUnless { it.isRoot } ?: return name
        return "$packageName.$name"
    }

    private fun addAppliedScripts(builds: Map<VirtualFile, FoundBuild>, claimed: MutableSet<VirtualFile>) {
        val applied = LinkedHashMap<FoundBuild, MutableList<GradleFile>>()
        val unread = LinkedHashSet<FoundBuild>()
        val queue = ArrayDeque(builds.values.flatMap { build -> build.files.map { it.file to build } })
        fun add(script: VirtualFile, appliedBy: FoundBuild) {
            if (script in claimed) return
            val owner = generateSequence(script.parent) { it.parent }.firstNotNullOfOrNull(builds::get) ?: appliedBy
            if (isGenerated(owner.view, script)) return
            claimed += script
            applied.getOrPut(owner, ::ArrayList) += named(script, owner.view.root, Kind.APPLIED)
            queue += script to owner
        }
        fun follow() {
            while (true) {
                val (script, build) = queue.removeFirstOrNull() ?: return
                ProgressManager.checkCanceled()
                if (!script.name.endsWith(".gradle") && !script.name.endsWith(".kts")) continue
                val main = builds.getValue(build.main)
                for (one in PsiManager.getInstance(project).findFile(script)?.let(::appliedScripts).orEmpty()) {
                    // A plugin in an included build is applied to the main build, and its paths start there.
                    val file = one.findIn(build.view.root, listOfNotNull(script.parent, main.view.root))
                    if (file != null) add(file, build) else if (!one.isRemote) unread += listOf(build, main)
                }
            }
        }
        follow()
        // Something is applied in a way we can't read, so offer whatever is in the folder where such scripts usually are.
        for (build in unread.toList()) build.view.root.findChild("gradle")?.let(::scriptsUnder)?.forEach { add(it, build) }
        follow()
        for ((build, files) in applied) build.files += files.sortedWith(compareBy(NaturalComparator.INSTANCE) { it.label + "/" + it.detail })
    }

    /** Whether [file] is under the build folder of a module, or excluded from the project. */
    private fun isGenerated(view: BuildView, file: VirtualFile): Boolean =
        ProjectFileIndex.getInstance(project).isExcluded(file) || generateSequence(file) { it.parent }
            .takeWhile { it != view.root }
            .any { dir -> dir.name == "build" && dir.isDirectory && dir.parent?.let(view::pathOf) != null }

    /** Gradle calls an included build after its folder, whatever its root project is called. */
    private fun nameOf(build: FoundBuild): String = if (build.isMain) projectName(build.view) else build.view.root.name

    private fun projectName(view: BuildView): String =
        view.settings?.rootProjectName?.ifBlank { null } ?: view.synced?.name ?: view.root.name

    private fun placeOf(build: FoundBuild): String {
        val from = if (build.isMain) project.basePath?.let(::directory) else build.main
        return from?.let { pathFrom(it, build.view.root) } ?: build.view.root.path
    }

    private fun pathFrom(root: VirtualFile, file: VirtualFile): String = FileUtil.getRelativePath(root.path, file.path, '/') ?: file.path

    private fun directory(path: String): VirtualFile? =
        LocalFileSystem.getInstance().findFileByPath(FileUtil.toSystemIndependentName(path))?.takeIf { it.isDirectory }

    private companion object {
        /** By segment, so that `:a:b` comes before `:a-b`. */
        val MODULE_ORDER: Comparator<String> = Comparator { first, second ->
            val (a, b) = first.split(':') to second.split(':')
            a.zip(b) { x, y -> NaturalComparator.INSTANCE.compare(x, y) }.firstOrNull { it != 0 }
                ?: (a.size - b.size).takeIf { it != 0 } ?: first.compareTo(second)
        }

        /** What a module applies to have precompiled script plugins. */
        val PLUGIN_PLUGINS = listOf("kotlin-dsl", "kotlin.dsl", "gradle-plugin", "gradlePlugin")

        val PLUGIN_SUFFIXES = listOf(".kts", ".gradle", ".settings", ".init")
    }
}

internal fun isGradleScript(name: String): Boolean = name.endsWith(".gradle") || name.endsWith(".gradle.kts")

private fun rootScriptIn(dir: VirtualFile): VirtualFile? = dir.findChild("build.gradle.kts") ?: dir.findChild("build.gradle")
