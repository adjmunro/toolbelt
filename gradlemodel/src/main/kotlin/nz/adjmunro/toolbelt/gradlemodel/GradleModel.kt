package nz.adjmunro.toolbelt.gradlemodel

import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.externalSystem.service.project.manage.ProjectDataImportListener
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.impl.LoadTextUtil
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.util.text.NaturalComparator
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.PsiManager
import nz.adjmunro.toolbelt.gradlemodel.script.SettingsScript
import nz.adjmunro.toolbelt.gradlemodel.script.settingsScript
import org.jetbrains.plugins.gradle.settings.GradleSettings
import java.util.concurrent.ConcurrentHashMap

internal val naturally: Comparator<String> = NaturalComparator.INSTANCE

/** Puts the synced model and the settings scripts together. */
@Service(Service.Level.PROJECT)
internal class GradleModel(private val project: Project) {
    /**
     * Each settings script as it was at the last sync, by the real path of its folder. A module that the synced model has
     * and the script doesn't may come from a plugin or from code we can't read. If the script did have it, someone has
     * removed it.
     */
    private val scriptsAtSync = ConcurrentHashMap<String, ScriptAtSync>()

    fun linkedRoots(): List<VirtualFile> {
        val base = project.basePath
        val linked = GradleSettings.getInstance(project).linkedProjectsSettings.mapNotNull { it.externalProjectPath }
            .sortedWith(compareBy<String> { !FileUtil.pathsEqual(it, base) }.thenBy(naturally) { it })
            .mapNotNull(::directory).distinctBy { it.realPath }
        return linked.ifEmpty { listOfNotNull(base?.let(::directory)?.takeIf { settingsFileIn(it) != null || defaultScriptIn(it) != null }) }
    }

    fun builds(): List<GradleBuild> {
        val sources = LinkedHashMap<String, Source>()
        for (main in linkedRoots()) for (source in sourcesOf(main)) sources.putIfAbsent(source.root.realPath, source)
        val known = sources.values.flatMapTo(HashSet()) { source -> source.modules.values.map { it.realPath } }
        return sources.values.map { build(it, known) }
    }

    /** To be told apart later from what has been taken out of the scripts. Only keeps the text, as it may be on the EDT. */
    fun synced() {
        for (build in syncedBuilds(project)) {
            val root = directory(build.root) ?: continue
            val file = settingsFileIn(root) ?: continue
            scriptsAtSync[root.realPath] = ScriptAtSync(file.name, textOf(file))
        }
    }

    /** A build, and what is known about it. */
    private inner class Source(val root: VirtualFile, val main: VirtualFile, val prefix: String) {
        val synced: SyncedBuild? = syncedBuilds(project).firstOrNull { directory(it.root)?.realPath == root.realPath }
        val settingsFile: VirtualFile? = settingsFileIn(root)
        val settings: SettingsScript? = settingsFile?.let(PsiManager.getInstance(project)::findFile)?.let(::settingsScript)

        /** Module paths, and folders of included builds, that the script had at the last sync and has no longer. */
        val removed: Set<String> = removedSinceSync()

        val includedBuilds: List<VirtualFile> = settings?.let(::includedBuildsOf).orEmpty().mapNotNull { folder(it) }

        /** Without the ones that can only be guessed. The root is one of them. */
        val modules: Map<String, VirtualFile> = findModules()

        /** A folder from a script or from the synced model, under the path that the user opened. */
        fun folder(path: String): VirtualFile? {
            val real = main.realPath
            if (real != main.path && (path == real || path.startsWith("$real/"))) {
                directory(main.path + path.removePrefix(real))?.let { return it }
            }
            return directory(path)
        }

        /** As Gradle does it, from where the settings script really is. */
        fun resolve(path: String): String =
            FileUtil.toCanonicalPath(if (FileUtil.isAbsolute(path)) path else "${root.realPath}/$path", '/')

        fun includedBuildsOf(script: SettingsScript): List<String> = script.includedBuilds.map(::resolve)

        private fun removedSinceSync(): Set<String> {
            val file = settingsFile
            if (synced == null || file == null) return emptySet()
            if (!synced.isOlderThan(file)) {
                scriptsAtSync[root.realPath] = ScriptAtSync(file.name, textOf(file))
                return emptySet()
            }
            val before = scriptsAtSync.computeIfAbsent(root.realPath) { ScriptAtSync(file.name, textOf(file)) }.read(project)
            return before.paths + includedBuildsOf(before) - settings?.paths.orEmpty() - settings?.let(::includedBuildsOf).orEmpty().toSet()
        }

        private fun findModules(): Map<String, VirtualFile> {
            val found = LinkedHashMap<String, VirtualFile>()
            for ((path, dir) in synced?.projects.orEmpty()) if (path !in removed) folder(dir)?.let { found[path] = it }
            found[":"] = root
            val taken = if (synced == null) emptySet() else found.values.mapTo(HashSet()) { it.realPath }
            for (path in settings?.paths.orEmpty()) {
                if (path in found) continue
                val dir = folder(resolve(settings?.projectDirs?.get(path) ?: path.removePrefix(":").replace(':', '/'))) ?: continue
                // The script can rename a project, and then the sync knows better than the `include`.
                if (dir.realPath !in taken) found[path] = dir
            }
            return found
        }
    }

    /** [main] and every build it includes, directly or not. */
    private fun sourcesOf(main: VirtualFile): List<Source> {
        val found = LinkedHashMap<String, Source>()
        val removed = HashSet<String>()
        fun visit(root: VirtualFile, prefix: String) {
            ProgressManager.checkCanceled()
            if (root.realPath in found) return
            val source = Source(root, main, prefix)
            found[root.realPath] = source
            removed += source.removed
            for (included in source.includedBuilds) visit(included, ":" + included.name)
            root.findChild("buildSrc")?.takeIf(::isBuildSrc)?.let { visit(it, "$prefix:buildSrc") }
        }
        visit(main, "")
        for (build in syncedBuilds(project)) {
            if (directory(build.mainRoot)?.realPath != main.realPath || build.root in removed) continue
            found.getValue(main.realPath).folder(build.root)?.let { visit(it, build.prefix) }
        }
        // The same order whether or not there has been a sync.
        return found.values.sortedWith(compareBy<Source> { it.root != main }.thenBy(naturally) { FileUtil.getRelativePath(main.path, it.root.path, '/') ?: it.root.path })
    }

    /** Gradle takes no notice of an empty one. */
    private fun isBuildSrc(dir: VirtualFile): Boolean =
        dir.isDirectory && (settingsFileIn(dir) != null || defaultScriptIn(dir) != null || dir.findChild("src") != null)

    private fun build(source: Source, known: Set<String>): GradleBuild {
        val prefix = source.synced?.prefix ?: source.prefix
        val modules = HashMap(source.modules)
        if (source.synced == null && source.settings?.hidesIncludes == true) {
            // Until Gradle can say what the script includes, a folder with a build script is the best guess.
            for (dir in moduleDirectories(source.root, depth = 8)) {
                if (dir.realPath in known) continue
                modules.putIfAbsent(":" + dir.path.removePrefix(source.root.path + "/").replace('/', ':'), dir)
            }
        }
        return GradleBuild(
            root = source.root,
            main = source.main,
            identityPath = prefix.ifEmpty { ":" },
            name = source.settings?.rootProjectName?.ifBlank { null } ?: source.synced?.name ?: source.root.name,
            settings = source.settingsFile,
            catalogs = source.settings?.catalogs.orEmpty().mapNotNull { path ->
                val file = source.resolve(path)
                source.folder(file.substringBeforeLast('/'))?.findChild(file.substringAfterLast('/'))?.takeUnless { it.isDirectory }
            },
            modules = modules.toSortedMap(MODULE_ORDER).map { (path, dir) ->
                GradleModule(path, if (path == ":") prefix.ifEmpty { ":" } else prefix + path, dir, scriptOf(source.settings, path, dir))
            },
        )
    }

    private fun scriptOf(settings: SettingsScript?, path: String, dir: VirtualFile): VirtualFile? {
        ProgressManager.checkCanceled()
        // Gradle looks no further if the script gives it a name.
        settings?.buildFileNames?.get(path)?.let { name -> return dir.findFileByRelativePath(name)?.takeUnless { it.isDirectory } }
        defaultScriptIn(dir)?.let { return it }
        if (settings?.computesBuildFileNames != true) return null
        // The names are worked out in code. They usually have the name of the project or of its folder in them.
        val scripts = dir.children.filter { !it.isDirectory && isGradleScript(it.name) && it.name !in SETTINGS_FILE_NAMES }
        return listOf(path.substringAfterLast(':'), dir.name)
            .firstNotNullOfOrNull { name -> scripts.firstOrNull { it.name == "$name.gradle" || it.name == "$name.gradle.kts" } }
            ?: scripts.singleOrNull()
    }

    private fun directory(path: String): VirtualFile? =
        LocalFileSystem.getInstance().findFileByPath(FileUtil.toSystemIndependentName(path))?.takeIf { it.isDirectory }

    private fun textOf(file: VirtualFile): String =
        (FileDocumentManager.getInstance().getCachedDocument(file)?.immutableCharSequence ?: LoadTextUtil.loadText(file)).toString()

    companion object {
        fun getInstance(project: Project): GradleModel = project.service()
    }
}

private class ScriptAtSync(private val name: String, private val text: String) {
    @Volatile
    private var script: SettingsScript? = null

    fun read(project: Project): SettingsScript = script ?: run {
        val type = FileTypeManager.getInstance().getFileTypeByFileName(name)
        PsiFileFactory.getInstance(project).createFileFromText(name, type, text).let(SettingsScript::parse).also { script = it }
    }
}

internal class GradleModelSyncListener(private val project: Project) : ProjectDataImportListener {
    override fun onImportFinished(projectPath: String?) = runReadActionBlocking { GradleModel.getInstance(project).synced() }
}

/** With both in a folder, Gradle takes the Groovy one and ignores the other. */
private fun defaultScriptIn(dir: VirtualFile): VirtualFile? =
    listOf("build.gradle", "build.gradle.kts").firstNotNullOfOrNull { name -> dir.findChild(name)?.takeUnless { it.isDirectory } }

private val VirtualFile.realPath: String get() = canonicalPath ?: path

private fun isGradleScript(name: String): Boolean = name.endsWith(".gradle") || name.endsWith(".gradle.kts")
