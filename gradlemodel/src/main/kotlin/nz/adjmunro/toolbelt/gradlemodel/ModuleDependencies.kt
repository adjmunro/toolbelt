package nz.adjmunro.toolbelt.gradlemodel

import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.PsiManager
import com.intellij.util.containers.CollectionFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext
import nz.adjmunro.toolbelt.gradlemodel.script.BuildScript
import nz.adjmunro.toolbelt.gradlemodel.script.Mention
import nz.adjmunro.toolbelt.gradlemodel.script.Part
import nz.adjmunro.toolbelt.gradlemodel.script.ProjectAccessors
import java.nio.file.Files
import java.util.BitSet
import java.util.concurrent.ConcurrentHashMap

/** Puts the synced dependencies and the build scripts together. */
@Service(Service.Level.PROJECT)
internal class ModuleDependencies(private val project: Project) {
    private val model get() = GradleModel.getInstance(project)

    /** Whether someone wants to know what the scripts said at the last sync. Without that nothing is kept. */
    @Volatile
    private var isRemembering = false

    /**
     * What each build script said at the last sync. A dependency that is synced and that no script has may come from a
     * plugin or from code we can't read. If the script did have it, someone has removed it.
     */
    private val scriptsAtSync = ConcurrentHashMap<ProjectKey, Lazy<BuildScript>>()

    /** For tests, as [remember] reads the scripts in its own time. */
    internal val isUpToDate: Boolean get() = !isReading

    internal val remembered: Int get() = scriptsAtSync.size

    @Volatile
    private var isReading = false

    /** Keeps what the scripts said at each sync for as long as it runs, and forgets all of it when it is cancelled. */
    suspend fun remember() {
        isReading = true
        isRemembering = true
        try {
            // Hears of the sync that the IDE kept, which it only reads once the project is open. And of new folders.
            GradleChanges.getInstance(project).links.collectLatest {
                isReading = true
                readScripts()
                isReading = false
            }
        } finally {
            isRemembering = false
            scriptsAtSync.clear()
        }
    }

    /**
     * Keeps those that nobody has read since the last sync, before Git or someone else changes them. In small steps, so that
     * it holds nothing up while the project opens.
     */
    private suspend fun readScripts() = withContext(Dispatchers.IO) {
        val builds = readAction { model.builds() }
        for (build in builds) {
            val synced = readAction { model.syncedBuildOf(build.root, build.main) } ?: continue
            for (module in build.modules) {
                val key = keyOf(build, module)
                val file = module.script?.takeIf { !scriptsAtSync.containsKey(key) } ?: continue
                val text = readAction { if (file.isValid && !synced.isOlderThan(file)) model.textOf(file) else null } ?: continue
                // The IDE may not have noticed yet that it was changed while the IDE was closed.
                val changedAt = file.fileSystem.getNioPath(file)?.let { runCatching { Files.getLastModifiedTime(it).toMillis() }.getOrNull() } ?: continue
                if (changedAt <= synced.syncedAt) scriptsAtSync.putIfAbsent(key, readLater(file.name, text))
            }
        }
    }

    /** Remembers the scripts. Reads them one at a time, so that nothing has to wait for all of them. */
    fun synced() {
        if (!isRemembering) return
        val builds = runReadActionBlocking { model.builds() }
        for (build in builds) {
            val synced = runReadActionBlocking { model.syncedBuildOf(build.root, build.main) } ?: continue
            scriptsAtSync.keys.removeIf { it.root == build.root.realPath && it.path !in synced.projects }
            for (module in build.modules) runReadActionBlocking {
                val script = module.script?.takeIf { it.isValid && !synced.isOlderThan(it) } ?: return@runReadActionBlocking
                scriptsAtSync[keyOf(build, module)] = readLater(script.name, model.textOf(script))
            }
        }
    }

    private class ReadScript(val stamp: Long, val script: BuildScript)

    /**
     * What each script says now. The IDE drops the syntax trees of files that aren't open at the next garbage collection, and
     * to build those of 500 scripts again takes 0.1 s.
     */
    private val scriptsNow = CollectionFactory.createConcurrentWeakMap<VirtualFile, ReadScript>()

    private fun scriptNow(file: VirtualFile): BuildScript {
        val document = FileDocumentManager.getInstance().getCachedDocument(file)
        val stamp = document?.modificationStamp ?: file.modificationStamp
        scriptsNow[file]?.takeIf { it.stamp == stamp }?.let { return it.script }
        val script = PsiManager.getInstance(project).findFile(file)?.let(BuildScript::parse) ?: BuildScript.EMPTY
        // An edit reaches the syntax tree a little later than the text.
        if (document == null || PsiDocumentManager.getInstance(project).isCommitted(document)) scriptsNow[file] = ReadScript(stamp, script)
        return script
    }

    private fun readLater(name: String, text: String): Lazy<BuildScript> = lazy {
        val type = FileTypeManager.getInstance().getFileTypeByFileName(name)
        BuildScript.parse(PsiFileFactory.getInstance(project).createFileFromText(name, type, text))
    }

    fun read(builds: List<GradleBuild>): KnownDependencies {
        val modules = LinkedHashMap<ProjectKey, GradleModule>()
        for (build in builds) for (module in build.modules) modules[keyOf(build, module)] = module
        val dependencies = LinkedHashMap<Pair<ProjectKey, ProjectKey>, ModuleDependency>()
        fun add(link: Link, isDeclared: Boolean) {
            val pair = link.from.project to link.to.project
            val one = ModuleDependency(modules[pair.first] ?: return, modules[pair.second] ?: return, link.from.part != Part.MAIN, isDeclared)
            val other = dependencies[pair]
            // What the code itself needs says more than what its tests do.
            if (one.from != one.to && (other == null || other.isForTests && !one.isForTests)) dependencies[pair] = one
        }

        val declared = LinkedHashSet<Link>()
        val synced = LinkedHashSet<Link>()
        val heldBack = LinkedHashSet<Link>()
        for (build in builds) {
            val reader = BuildReader(build)
            declared += reader.declared()
            val (known, unsure) = reader.onlySynced()
            synced += known
            heldBack += unsure
        }
        val left = unexplained(declared, synced)
        for (link in declared) add(link, isDeclared = true)
        for (link in left) add(link, isDeclared = false)
        // Only worth mentioning if it would be on the map.
        val isIncomplete = heldBack.isNotEmpty() && unexplained(declared + left, heldBack).any { (from, to) ->
            from.project in modules && to.project in modules && (from.project to to.project) !in dependencies
        }
        return KnownDependencies(dependencies.values.toList(), isIncomplete)
    }

    private inner class BuildReader(private val build: GradleBuild) {
        private val root = build.root.realPath
        private val synced: SyncedBuild? = model.syncedBuildOf(build.root, build.main)
        private val syncedDependencies: SyncedDependencies? = synced?.let { syncedDependencies(project)[it.mainRoot] }

        /** What each script said at the sync. */
        private val then = scriptsAtSync.filterTo(HashMap()) { it.key.root == root }

        /** Projects whose script has changed since, and no one knows what it said. */
        private val unknown = HashSet<ProjectKey>()

        private val now: Map<ProjectKey, BuildScript> = build.modules.associate { module ->
            ProgressManager.checkCanceled()
            val key = keyOf(build, module)
            val file = module.script
            val script = file?.let(::scriptNow) ?: BuildScript.EMPTY
            if (synced != null && file != null) {
                if (!synced.isOlderThan(file)) then[key] = lazyOf(script) else if (key !in then) unknown += key
            }
            key to script
        }

        private fun accessors(paths: Collection<String>) = ProjectAccessors(build.name, paths)

        fun declared(): List<Link> = declaredIn(now, accessors(build.modules.map { it.path }))

        private fun declaredIn(scripts: Map<ProjectKey, BuildScript>, accessors: ProjectAccessors): List<Link> = scripts.flatMap { (key, script) ->
            script.dependencies.mapNotNull { dependency ->
                val from = if (dependency.from == null) key.path else dependency.from.path(key.path, accessors) ?: return@mapNotNull null
                val to = dependency.to.path(key.path, accessors) ?: return@mapNotNull null
                // A test source set can have any name, and the sync knows what it is for.
                val sourceSets = syncedDependencies?.sourceSets?.get(ProjectKey(root, from)).orEmpty()
                val part = dependency.sourceSets.mapNotNull(sourceSets::get).firstOrNull { it != Part.MAIN } ?: dependency.part
                Link(CodePart(ProjectKey(root, from), part), CodePart(ProjectKey(root, to), if (dependency.onFixtures) Part.FIXTURES else Part.MAIN))
            }
        }

        /**
         * What the sync knows and no script of that time explains, without what someone has taken out of a script since. The
         * second list is what may be just that, as nobody knows what the script said.
         */
        fun onlySynced(): Pair<List<Link>, List<Link>> {
            if (synced == null || syncedDependencies == null) return emptyList<Link>() to emptyList()
            val then = then.mapValues { it.value.value }
            val accessors = accessors(synced.projects.keys + build.modules.map { it.path })
            val removed = Removed(then, accessors)
            // The other builds are part of the way from one module to the next, but each reports for itself.
            return unexplained(declaredIn(then, accessors), syncedDependencies.parts) { syncedDependencies.uses }
                .filter { it.from.project.root == root && !removed.has(it) }
                // A project above may have said something about this one too.
                .partition { link -> above(link.from.project).none { it in unknown } }
        }

        /** [key] and every project above it. */
        private fun above(key: ProjectKey): Sequence<ProjectKey> =
            generateSequence(key.path) { path -> path.takeIf { it != ":" }?.substringBeforeLast(':')?.ifEmpty { ":" } }.map { ProjectKey(root, it) }

        /** What the scripts named at the sync and don't any longer. */
        private inner class Removed(private val then: Map<ProjectKey, BuildScript>, private val accessors: ProjectAccessors) {
            private val byProject = HashMap<ProjectKey, List<Pair<String, Part?>>>()

            fun has(link: Link): Boolean = link.to.project.root == root && removedFrom(link.from.project).any { (path, part) ->
                // Something that was there for tests says nothing about the rest.
                path == link.to.project.path && (part == null || part == Part.MAIN || link.from.part != Part.MAIN)
            }

            private fun removedFrom(key: ProjectKey): List<Pair<String, Part?>> = byProject.getOrPut(key) {
                // `subprojects { }` in the script of a project above.
                difference(key, BuildScript::mentions) + above(key).flatMap { difference(it, BuildScript::mentionsForOthers) }
            }

            private fun difference(key: ProjectKey, mentions: (BuildScript) -> Set<Mention>): List<Pair<String, Part?>> {
                fun paths(script: BuildScript?) = script?.let(mentions).orEmpty().mapNotNull { (project, part) -> project.path(key.path, accessors)?.let { it to part } }
                return paths(then[key]) - paths(now[key]).toSet()
            }
        }
    }

    private fun unexplained(known: Collection<Link>, candidates: Collection<Link>): List<Link> = unexplained(known, emptyList()) { number ->
        val uses = HashMap<Int, BitSet>()
        for ((from, to) in candidates) uses.getOrPut(number(from), ::BitSet).set(number(to))
        uses
    }

    /** With numbers for the parts, as the synced model has a great many links between them. Those of [first] are their places in it. */
    private fun unexplained(known: Collection<Link>, first: List<CodePart>, candidates: ((CodePart) -> Int) -> Map<Int, BitSet>): List<Link> {
        val numbers = LinkedHashMap<CodePart, Int>()
        fun number(part: CodePart) = numbers.getOrPut(part) { numbers.size }
        first.forEach(::number)
        val knownEdges = known.mapTo(ArrayList()) { (from, to) -> Edge(number(from), number(to)) }
        val uses = candidates(::number)
        // Tests can use the code they test and what it shares for them, and with that whatever those can.
        for (key in numbers.keys.mapTo(LinkedHashSet()) { it.project }) {
            val (main, fixtures, test) = listOf(Part.MAIN, Part.FIXTURES, Part.TEST).map { number(CodePart(key, it)) }
            knownEdges += listOf(Edge(fixtures, main), Edge(test, main), Edge(test, fixtures))
        }
        val parts = numbers.keys.toList()
        return unexplained(numbers.size, knownEdges, uses).map { (from, to) -> Link(parts[from], parts[to]) }
    }

    private fun keyOf(build: GradleBuild, module: GradleModule) = ProjectKey(build.root.realPath, module.path)

    companion object {
        fun getInstance(project: Project): ModuleDependencies = project.service()
    }
}
