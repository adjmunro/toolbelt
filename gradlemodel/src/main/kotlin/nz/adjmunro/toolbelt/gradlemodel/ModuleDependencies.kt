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
import nz.adjmunro.toolbelt.gradlemodel.script.BuildScript
import nz.adjmunro.toolbelt.gradlemodel.script.Part
import nz.adjmunro.toolbelt.gradlemodel.script.ProjectReference
import nz.adjmunro.toolbelt.gradlemodel.script.accessorOf
import nz.adjmunro.toolbelt.gradlemodel.script.buildScript
import java.util.concurrent.ConcurrentHashMap

/** Puts the synced dependencies and the build scripts together. */
@Service(Service.Level.PROJECT)
internal class ModuleDependencies(private val project: Project) {
    private val model get() = GradleModel.getInstance(project)

    /** A project of a build, by the real path of the build's folder. */
    private data class Key(val root: String, val path: String)

    /** Some of the code of a project. */
    private data class Node(val project: Key, val part: Part)

    /**
     * What each build script said at the last sync. A dependency that is synced and that no script has may come from a
     * plugin or from code we can't read. If the script did have it, someone has removed it.
     */
    private val scriptsAtSync = ConcurrentHashMap<Key, Lazy<BuildScript>>()

    private class Original(val stamp: Long, val script: Lazy<BuildScript>)

    /**
     * Scripts before their first edit, by path. After a restart the synced model is there, but nobody has read the scripts
     * it goes with.
     */
    private val originals = ConcurrentHashMap<String, Original>()

    /** On the EDT at every key press in a script, so it only keeps the text, once. */
    fun aboutToEdit(file: VirtualFile, document: Document) {
        if (originals.containsKey(file.path) || FileDocumentManager.getInstance().isFileModified(file)) return
        originals[file.path] = Original(file.timeStamp, readLater(file.name, document.text))
    }

    private fun originalOf(file: VirtualFile, synced: SyncedBuild): Lazy<BuildScript>? =
        originals[file.path]?.takeIf { it.stamp <= synced.syncedAt }?.script

    /** Remembers the scripts. Reads them one at a time, so that nothing has to wait for all of them. */
    fun synced() {
        originals.clear()
        val builds = runReadActionBlocking { model.builds() }
        for (build in builds) {
            val synced = runReadActionBlocking { model.syncedBuildOf(build.root, build.main) } ?: continue
            // Another linked project has been synced, not this one.
            if (synced.isStale) continue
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
        val modules = LinkedHashMap<Key, GradleModule>()
        for (build in builds) for (module in build.modules) modules[keyOf(build, module)] = module
        val dependencies = LinkedHashMap<Pair<Key, Key>, ModuleDependency>()
        fun add(from: Node, to: Node, isDeclared: Boolean) {
            val pair = from.project to to.project
            val one = ModuleDependency(modules[pair.first] ?: return, modules[pair.second] ?: return, from.part != Part.MAIN, isDeclared)
            val other = dependencies[pair]
            // What the code itself needs says more than what its tests do.
            if (one.from != one.to && (other == null || other.isForTests && !one.isForTests)) dependencies[pair] = one
        }

        val declared = LinkedHashSet<Pair<Node, Node>>()
        val onlySynced = LinkedHashSet<Pair<Node, Node>>()
        for (build in builds) {
            val now = scriptsOf(build)
            val paths = build.modules.map { it.path }
            declared += declaredIn(build, now, paths)
            onlySynced += onlySynced(build, now)
        }
        for ((from, to) in declared) add(from, to, isDeclared = true)
        for ((from, to) in unexplained(declared, onlySynced)) add(from, to, isDeclared = false)
        return dependencies.values.toList()
    }

    private fun scriptsOf(build: GradleBuild): Map<Key, BuildScript> {
        val synced = model.syncedBuildOf(build.root, build.main)
        return build.modules.associate { module ->
            ProgressManager.checkCanceled()
            val key = keyOf(build, module)
            val file = module.script
            val script = file?.let(PsiManager.getInstance(project)::findFile)?.let(::buildScript) ?: BuildScript.EMPTY
            if (synced != null && file != null) {
                // An edited one that no one has read since the sync is as close to it as we can get.
                if (synced.isOlderThan(file)) scriptsAtSync.putIfAbsent(key, originalOf(file, synced) ?: lazyOf(script))
                else scriptsAtSync[key] = lazyOf(script)
            }
            key to script
        }
    }

    private fun declaredIn(build: GradleBuild, scripts: Map<Key, BuildScript>, paths: Collection<String>): List<Pair<Node, Node>> {
        val root = build.root.realPath
        val accessors = accessorsOf(build, paths)
        return scripts.flatMap { (key, script) ->
            script.dependencies.mapNotNull { dependency ->
                val from = if (dependency.from == null) key.path else dependency.from.path(key.path, accessors) ?: return@mapNotNull null
                val to = dependency.to.path(key.path, accessors) ?: return@mapNotNull null
                Node(Key(root, from), dependency.part) to Node(Key(root, to), if (dependency.onFixtures) Part.FIXTURES else Part.MAIN)
            }
        }
    }

    /** The root project has an accessor by its name, but a module that is called the same comes first. */
    private fun accessorsOf(build: GradleBuild, paths: Collection<String>): Map<String, String> =
        mapOf(accessorOf(build.name) to ":") + paths.filter { it != ":" }.associateBy(::accessorOf)

    /** What the sync knows and no script of that time explains, without what someone has taken out of a script since. */
    private fun onlySynced(build: GradleBuild, now: Map<Key, BuildScript>): List<Pair<Node, Node>> {
        val synced = model.syncedBuildOf(build.root, build.main) ?: return emptyList()
        val root = build.root.realPath
        val roots = HashMap<String, String>()
        fun nodeOf(part: SyncedPart) = Node(Key(roots.getOrPut(part.root) { model.directory(part.root)?.realPath ?: part.root }, part.path), part.part)
        val all = syncedDependencies(project)[synced.mainRoot].orEmpty().map { (from, to) -> nodeOf(from) to nodeOf(to) }
            .filter { (from, to) -> from.project != to.project }
        val then = scriptsAtSync.filterKeys { it.root == root }.mapValues { it.value.value }
        val paths = synced.projects.keys + build.modules.map { it.path }
        // The other builds are part of the way from one module to the next, but each reports for itself.
        val unexplained = unexplained(declaredIn(build, then, paths), all).filter { (from, _) -> from.project.root == root }

        val accessors = accessorsOf(build, paths)
        fun named(references: Set<ProjectReference>, key: Key) = references.mapNotNullTo(HashSet()) { it.path(key.path, accessors) }
        val removed = HashMap<Key, Set<String>>()
        fun removedFrom(key: Key): Set<String> = removed.getOrPut(key) {
            val (before, after) = (then[key] ?: BuildScript.EMPTY) to (now[key] ?: BuildScript.EMPTY)
            val own = named(before.mentions, key) - named(after.mentions, key)
            // `subprojects { }` in the script of a project above.
            val above = generateSequence(key.path) { path -> path.takeIf { it != ":" }?.substringBeforeLast(':')?.ifEmpty { ":" } }.map { Key(root, it) }
            above.flatMapTo(HashSet(own)) { parent ->
                named(then[parent]?.mentionsForOthers.orEmpty(), parent) - named(now[parent]?.mentionsForOthers.orEmpty(), parent)
            }
        }
        return unexplained.filterNot { (from, to) -> to.project.root == root && to.project.path in removedFrom(from.project) }
    }

    private fun unexplained(known: Collection<Pair<Node, Node>>, candidates: Collection<Pair<Node, Node>>): List<Pair<Node, Node>> {
        val numbers = LinkedHashMap<Node, Int>()
        fun number(node: Node) = numbers.getOrPut(node) { numbers.size }
        fun edges(pairs: Collection<Pair<Node, Node>>) = pairs.map { (from, to) -> Edge(number(from), number(to)) }
        val knownEdges = edges(known).toMutableList()
        val candidateEdges = edges(candidates)
        // Tests can use the code they test and what it shares for them, and with that whatever those can.
        for (key in numbers.keys.mapTo(LinkedHashSet()) { it.project }) {
            val (main, fixtures, test) = listOf(Part.MAIN, Part.FIXTURES, Part.TEST).map { number(Node(key, it)) }
            knownEdges += listOf(Edge(fixtures, main), Edge(test, main), Edge(test, fixtures))
        }
        val nodes = numbers.keys.toList()
        return unexplained(numbers.size, knownEdges, candidateEdges).map { (from, to) -> nodes[from] to nodes[to] }
    }

    private fun keyOf(build: GradleBuild, module: GradleModule) = Key(build.root.realPath, module.path)

    companion object {
        fun getInstance(project: Project): ModuleDependencies = project.service()
    }
}
