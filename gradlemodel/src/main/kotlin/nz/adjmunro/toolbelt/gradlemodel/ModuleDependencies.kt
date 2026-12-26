package nz.adjmunro.toolbelt.gradlemodel

import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.PsiManager
import kotlinx.coroutines.awaitCancellation
import nz.adjmunro.toolbelt.gradlemodel.script.BuildScript
import nz.adjmunro.toolbelt.gradlemodel.script.Mention
import nz.adjmunro.toolbelt.gradlemodel.script.Part
import nz.adjmunro.toolbelt.gradlemodel.script.ProjectAccessors
import nz.adjmunro.toolbelt.gradlemodel.script.buildScript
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

    private class Original(val stamp: Long, val script: Lazy<BuildScript>)

    /**
     * Scripts before their first edit, by path. After a restart the synced model is there, but nobody has read the scripts
     * it goes with.
     */
    private val originals = ConcurrentHashMap<String, Original>()

    /** Keeps what the scripts said at each sync for as long as it runs, and forgets all of it when it is cancelled. */
    suspend fun remember(): Nothing {
        isRemembering = true
        try {
            awaitCancellation()
        } finally {
            isRemembering = false
            scriptsAtSync.clear()
            originals.clear()
        }
    }

    /** On the EDT at every key press in a script, so it only keeps the text, once. */
    fun aboutToChange(file: VirtualFile, document: Document) {
        if (!isRemembering || originals.containsKey(file.path) || FileDocumentManager.getInstance().isFileModified(file)) return
        originals[file.path] = Original(file.timeStamp, readLater(file.name, document.text))
    }

    private fun originalOf(file: VirtualFile, synced: SyncedBuild): Lazy<BuildScript>? =
        originals[file.path]?.takeIf { it.stamp <= synced.syncedAt }?.script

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

    private fun readLater(name: String, text: String): Lazy<BuildScript> = lazy {
        val type = FileTypeManager.getInstance().getFileTypeByFileName(name)
        BuildScript.parse(PsiFileFactory.getInstance(project).createFileFromText(name, type, text))
    }

    fun read(builds: List<GradleBuild>): List<ModuleDependency> {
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
        val certain = LinkedHashSet<Link>()
        val possible = LinkedHashSet<Link>()
        for (build in builds) {
            val reader = BuildReader(build)
            declared += reader.declared()
            val (sure, others) = reader.onlySynced()
            certain += sure
            possible += others
        }
        for (link in declared) add(link, isDeclared = true)
        for (link in certain + unexplained(declared + certain, possible)) add(link, isDeclared = false)
        return dependencies.values.toList()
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
            val script = file?.let(PsiManager.getInstance(project)::findFile)?.let(::buildScript) ?: BuildScript.EMPTY
            if (synced != null && file != null) {
                val atSync = if (!synced.isOlderThan(file)) lazyOf(script) else then[key] ?: originalOf(file, synced)
                if (atSync == null) unknown += key else {
                    then[key] = atSync
                    if (isRemembering) scriptsAtSync[key] = atSync
                }
            }
            key to script
        }

        private fun accessors(paths: Collection<String>) = ProjectAccessors(build.name, paths)

        fun declared(): List<Link> = declaredIn(now, accessors(build.modules.map { it.path })).map { it.first }

        /** Every dependency in [scripts], and whether whoever uses the module can use it too. */
        private fun declaredIn(scripts: Map<ProjectKey, BuildScript>, accessors: ProjectAccessors): List<Pair<Link, Boolean>> = scripts.flatMap { (key, script) ->
            script.dependencies.mapNotNull { dependency ->
                val from = if (dependency.from == null) key.path else dependency.from.path(key.path, accessors) ?: return@mapNotNull null
                val to = dependency.to.path(key.path, accessors) ?: return@mapNotNull null
                // A test source set can have any name, and the sync knows what it is for.
                val sourceSets = syncedDependencies?.sourceSets?.get(ProjectKey(root, from)).orEmpty()
                val part = dependency.sourceSets.mapNotNull(sourceSets::get).firstOrNull { it != Part.MAIN } ?: dependency.part
                Link(CodePart(ProjectKey(root, from), part), CodePart(ProjectKey(root, to), if (dependency.onFixtures) Part.FIXTURES else Part.MAIN)) to dependency.isPassedOn
            }
        }

        /**
         * What the sync knows and no script of that time explains, without what someone has taken out of a script since. The
         * first are there for certain. The others only if nothing else leads there now.
         */
        fun onlySynced(): Pair<List<Link>, List<Link>> {
            if (synced == null || syncedDependencies == null) return emptyList<Link>() to emptyList()
            val then = then.mapValues { it.value.value }
            val accessors = accessors(synced.projects.keys + build.modules.map { it.path })
            val declared = declaredIn(then, accessors)
            val certain = notPassedOn(syncedDependencies, declared)
            // The other builds are part of the way from one module to the next, but each reports for itself.
            val removed = Removed(then, accessors)
            // A project above may have said something about this one too.
            fun isKnown(key: ProjectKey) = above(key).none { it in unknown }
            fun isWanted(link: Link) = link.from.project.root == root && isKnown(link.from.project) && !removed.has(link)
            return certain.filter(::isWanted) to unexplained(declared.map { it.first } + certain, syncedDependencies.links.keys).filter(::isWanted)
        }

        /**
         * Those of [synced] that the code itself can use, and that no other module it uses can have passed on. So something has
         * added them right there. In doubt it leaves one out.
         */
        private fun notPassedOn(synced: SyncedDependencies, declared: List<Pair<Link, Boolean>>): List<Link> {
            val isPassedOn = declared.groupBy({ it.first }, { it.second }).mapValues { (_, each) -> each.any { it } }
            // Numbers, as there can be a great many of these, and each is compared with all that are next to it.
            val numbers = HashMap<CodePart, Int>()
            fun number(node: CodePart) = numbers.getOrPut(node) { numbers.size }
            val passedOnBy = HashMap<Int, BitSet>()
            fun passOn(link: Link) = passedOnBy.getOrPut(number(link.from), ::BitSet).set(number(link.to))
            for ((link, classpaths) in synced.links) if (link !in isPassedOn && classpaths.any { it != Classpath.RUNTIME }) passOn(link)
            for ((link, isPassed) in isPassedOn) if (isPassed) passOn(link)

            return synced.onCompile.flatMap { (from, targets) ->
                ProgressManager.checkCanceled()
                val fromOthers = BitSet()
                fun has(node: CodePart) = passedOnBy[number(node)]?.let(fromOthers::or)
                for (to in targets) {
                    has(to)
                    // The fixtures of a module can pass on the module itself.
                    if (to.part != Part.MAIN) fromOthers.set(number(to.copy(part = Part.MAIN)))
                }
                val main = from.copy(part = Part.MAIN)
                if (from.part == Part.TEST) has(from.copy(part = Part.FIXTURES))
                targets.map { Link(from, it) }.filter { link ->
                    // Tests have whatever the code they test has.
                    val isInherited = from.part == Part.TEST && Link(main, link.to).let { it in synced.links || it in isPassedOn }
                    link !in isPassedOn && !isInherited && !fromOthers[number(link.to)]
                }
            }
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

    private fun unexplained(known: Collection<Link>, candidates: Collection<Link>): List<Link> {
        val numbers = LinkedHashMap<CodePart, Int>()
        fun number(node: CodePart) = numbers.getOrPut(node) { numbers.size }
        fun edges(links: Collection<Link>) = links.map { (from, to) -> Edge(number(from), number(to)) }
        val knownEdges = edges(known).toMutableList()
        val candidateEdges = edges(candidates)
        // Tests can use the code they test and what it shares for them, and with that whatever those can.
        for (key in numbers.keys.mapTo(LinkedHashSet()) { it.project }) {
            val (main, fixtures, test) = listOf(Part.MAIN, Part.FIXTURES, Part.TEST).map { number(CodePart(key, it)) }
            knownEdges += listOf(Edge(fixtures, main), Edge(test, main), Edge(test, fixtures))
        }
        val nodes = numbers.keys.toList()
        return unexplained(numbers.size, knownEdges, candidateEdges).map { (from, to) -> Link(nodes[from], nodes[to]) }
    }

    private fun keyOf(build: GradleBuild, module: GradleModule) = ProjectKey(build.root.realPath, module.path)

    companion object {
        fun getInstance(project: Project): ModuleDependencies = project.service()
    }
}
