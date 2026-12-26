package nz.adjmunro.toolbelt.gradlefiles

import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.util.text.NaturalComparator
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiManager
import com.intellij.util.concurrency.annotations.RequiresReadLock
import nz.adjmunro.toolbelt.gradlefiles.GradleFile.Kind
import nz.adjmunro.toolbelt.gradlemodel.GradleBuild
import nz.adjmunro.toolbelt.gradlemodel.GradleModule
import nz.adjmunro.toolbelt.gradlemodel.gradleBuilds
import org.jetbrains.kotlin.psi.KtFile

/**
 * Finds the Gradle files of a project. It uses no index, so it works while the IDE is indexing, and nothing from Gradle
 * but the last sync, so it works before the first one.
 */
@RequiresReadLock
internal fun readGradleFiles(project: Project): List<BuildFiles> = GradleFilesReader(project).read()

private class GradleFilesReader(private val project: Project) {
    private val builds = gradleBuilds(project).associate { it.root to Listed(it) }

    /** By real path, as a script can name a file by another path than the one the user opened. */
    private val claimed = HashSet<String>()

    private class Listed(val build: GradleBuild) {
        val files = ArrayList<GradleFile>()
        val directories = build.modules.mapTo(HashSet()) { it.directory }
    }

    fun read(): List<BuildFiles> {
        fun claim(files: List<GradleFile>) = files.filter { claimed.add(it.file.realPath) }
        // Each round in full before the next, so that a file goes to the build that has the best claim to it.
        for (listed in builds.values) listed.files += claim(wholeBuildFiles(listed.build))
        // Two modules can have the same folder through a symlink, and are still two modules. Without one, the first has it.
        val ofModules = HashSet<VirtualFile>()
        for (listed in builds.values) {
            listed.files += modules(listed.build).filter { it.file.realPath !in claimed && ofModules.add(it.file) }
        }
        for (listed in builds.values) listed.files.mapTo(claimed) { it.file.realPath }
        for (listed in builds.values) listed.files += claim(precompiledPlugins(listed.build))
        addAppliedScripts()

        return builds.values.filter { it.files.isNotEmpty() }.map { listed ->
            val name = nameOf(listed.build)
            BuildFiles(listed.build.root, name, placeOf(listed.build).takeIf { it != name && it != "." }, listed.files)
        }
    }

    private fun wholeBuildFiles(build: GradleBuild): List<GradleFile> {
        val root = build.root
        val script = build.modules.first().script
        val catalogs = root.findChild("gradle")?.children.orEmpty().filter { it.name.endsWith(".versions.toml") }
            // The default one first.
            .sortedWith(compareBy<VirtualFile> { it.name != "libs.versions.toml" }.thenBy(NaturalComparator.INSTANCE) { it.name })
        val files = listOf(build.settings) + (catalogs + build.catalogs).distinct() + script + listOf(
            "gradle.properties",
            "local.properties",
            "gradle/wrapper/gradle-wrapper.properties",
            "gradle/gradle-daemon-jvm.properties",
        ).map(root::findFileByRelativePath)
        return files.filterNotNull().filterNot { it.isDirectory }.map { file ->
            // Without a colon, as `:name` would be the path of a module, and there may be one.
            if (file == script) GradleFile(file, build.name, "root  ${file.name}", Kind.BUILD, ":") else named(file, root, Kind.BUILD)
        }
    }

    private fun named(file: VirtualFile, root: VirtualFile, kind: Kind) =
        GradleFile(file, file.name, file.parent?.let { pathFrom(root, it) }?.takeIf { it != "." }, kind)

    private fun modules(build: GradleBuild): List<GradleFile> = build.modules.drop(1).mapNotNull { module ->
        module.script?.let { GradleFile(it, module.path, it.name, Kind.MODULE, module.path) }
    }

    private fun precompiledPlugins(build: GradleBuild): List<GradleFile> = build.modules.flatMap { module ->
        val main = module.directory.findFileByRelativePath("src/main") ?: return@flatMap emptyList()
        // An included build is mostly there for its plugins. In a big main build, only look where there can be some.
        if (build.isMain && !mayHavePlugins(module)) return@flatMap emptyList()
        listOf("kotlin", "groovy", "java").mapNotNull(main::findChild).flatMap(::scriptsUnder)
            .map { GradleFile(it, pluginId(it), it.name, Kind.PLUGIN) }
    }.sortedWith(compareBy(NaturalComparator.INSTANCE) { it.label })

    private fun mayHavePlugins(module: GradleModule): Boolean {
        val script = module.script?.let(PsiManager.getInstance(project)::findFile) ?: return false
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

    private fun addAppliedScripts() {
        val applied = LinkedHashMap<Listed, MutableList<GradleFile>>()
        val unread = LinkedHashSet<Listed>()
        val queue = ArrayDeque(builds.values.flatMap { listed -> listed.files.map { it.file to listed } })
        fun add(script: VirtualFile, appliedBy: Listed) {
            if (script.realPath in claimed) return
            val owner = generateSequence(script.parent) { it.parent }.firstNotNullOfOrNull(builds::get) ?: appliedBy
            if (isGenerated(owner, script)) return
            claimed += script.realPath
            applied.getOrPut(owner, ::ArrayList) += named(script, owner.build.root, Kind.APPLIED)
            queue += script to owner
        }
        fun follow() {
            while (true) {
                val (script, listed) = queue.removeFirstOrNull() ?: return
                ProgressManager.checkCanceled()
                if (!script.name.endsWith(".gradle") && !script.name.endsWith(".kts")) continue
                val main = builds[listed.build.main] ?: listed
                for (one in PsiManager.getInstance(project).findFile(script)?.let(::appliedScripts).orEmpty()) {
                    // A plugin in an included build is applied to the main build, and its paths start there.
                    val file = one.findIn(listed.build.root, listOfNotNull(script.parent, main.build.root))
                    if (file != null) add(asOpened(file, main.build.root), listed) else if (!one.isRemote) unread += listOf(listed, main)
                }
            }
        }
        follow()
        // Something is applied in a way we can't read, so offer whatever is in the folder where such scripts usually are.
        for (listed in unread.toList()) listed.build.root.findChild("gradle")?.let(::scriptsUnder)?.forEach { add(it, listed) }
        follow()
        for ((listed, files) in applied) listed.files += files.sortedWith(compareBy(NaturalComparator.INSTANCE) { it.label + "/" + it.detail })
    }

    /** The same file under the path that the user opened, if a script names it by its real one. */
    private fun asOpened(file: VirtualFile, main: VirtualFile): VirtualFile {
        val real = main.realPath
        if (real == main.path || !file.path.startsWith("$real/")) return file
        return main.findFileByRelativePath(file.path.removePrefix("$real/")) ?: file
    }

    /** Whether [file] is under the build folder of a module. Before a sync, Android Studio excludes the whole project, so that can't be asked. */
    private fun isGenerated(listed: Listed, file: VirtualFile): Boolean =
        generateSequence(file) { it.parent }.takeWhile { it != listed.build.root }
            .any { dir -> dir.name == "build" && dir.isDirectory && dir.parent in listed.directories }

    /** Gradle calls an included build after its folder, whatever its root project is called. */
    private fun nameOf(build: GradleBuild): String = if (build.isMain) build.name else build.root.name

    private fun placeOf(build: GradleBuild): String? {
        val from = if (build.isMain) project.basePath?.let(LocalFileSystem.getInstance()::findFileByPath) else build.main
        return from?.let { pathFrom(it, build.root) }
    }

    private fun pathFrom(root: VirtualFile, file: VirtualFile): String = FileUtil.getRelativePath(root.path, file.path, '/') ?: file.path

    private val VirtualFile.realPath: String get() = canonicalPath ?: path

    private companion object {
        /** What a module applies to have precompiled script plugins. */
        val PLUGIN_PLUGINS = listOf("kotlin-dsl", "kotlin.dsl", "gradle-plugin", "gradlePlugin")

        val PLUGIN_SUFFIXES = listOf(".kts", ".gradle", ".settings", ".init")
    }
}

internal fun isGradleScript(name: String): Boolean = name.endsWith(".gradle") || name.endsWith(".gradle.kts")
