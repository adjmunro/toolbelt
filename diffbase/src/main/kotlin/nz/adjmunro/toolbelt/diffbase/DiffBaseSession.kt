package nz.adjmunro.toolbelt.diffbase

import com.intellij.dvcs.repo.VcsRepositoryManager
import com.intellij.dvcs.repo.VcsRepositoryMappingListener
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.editor.colors.EditorColorsListener
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.editor.event.EditorFactoryEvent
import com.intellij.openapi.editor.event.EditorFactoryListener
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vcs.VcsException
import com.intellij.openapi.vcs.changes.ChangeListManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.openapi.vfs.newvfs.events.VFileMoveEvent
import com.intellij.openapi.vfs.newvfs.events.VFilePropertyChangeEvent
import com.intellij.vcsUtil.VcsUtil
import git4idea.commands.GitCommand
import git4idea.repo.GitRepository
import git4idea.repo.GitRepositoryChangeListener
import git4idea.repo.GitRepositoryManager
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.measureTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Follows the repositories, files and editors of a project while a base is in use. Disposing it on the
 * EDT removes every trace at once.
 *
 * One background worker runs all Git commands, one root at a time. Events only mark a root as due.
 */
class DiffBaseSession(private val project: Project, private val scope: CoroutineScope) : Disposable {
    /** A root as of the last look. It never changes, so any thread can read it. */
    private data class Root(
        val root: VirtualFile,
        val branch: String?,
        val base: Base,
        val resolution: Resolution,
        val files: List<ChangedFile>,
        val isPaused: Boolean,
        /** Where stacking tools keep their records, for a base that depends on them. */
        val recordFolder: String?,
    ) {
        val commit: String? get() = (resolution as? Resolution.Found)?.commit
        private val byPath: Map<String, ChangedFile> = files.associateBy { it.path.composed }

        operator fun get(path: String): ChangedFile? = byPath[path.composed]
    }

    private enum class Due { FILES, BASE }

    private val store = DiffBaseStore.getInstance(project)
    private val due = ConcurrentHashMap<String, Due>()
    private val wakeUp = Channel<Unit>(Channel.CONFLATED)
    private val indexCopy = GitIndexCopy()
    private val worker: Job

    @Volatile private var hurry = true
    @Volatile private var isWorking = false
    @Volatile private var isDisposed = false
    @Volatile private var roots: Map<String, Root> = emptyMap()

    @Volatile
    var changes: TreeChanges = TreeChanges.NONE
        private set

    // EDT only.
    private val documents = HashMap<Document, DocumentDiff>()

    val isSettled: Boolean get() = due.isEmpty() && !isWorking && documents.values.all { it.isSettled }

    init {
        val connection = project.messageBus.connect(this)
        connection.subscribe(GitRepository.GIT_REPO_CHANGE, GitRepositoryChangeListener(::repositoryChanged))
        connection.subscribe(VcsRepositoryManager.VCS_REPOSITORY_MAPPING_UPDATED, VcsRepositoryMappingListener { requestAll() })
        connection.subscribe(VirtualFileManager.VFS_CHANGES, object : BulkFileListener {
            override fun after(events: List<VFileEvent>) = filesChanged(events)
        })
        connection.subscribe(EditorColorsManager.TOPIC, EditorColorsListener { documents.values.forEach { it.repaint() } })
        val editors = EditorFactory.getInstance()
        editors.addEditorFactoryListener(
            object : EditorFactoryListener {
                override fun editorCreated(event: EditorFactoryEvent) = editorOpened(event.editor)

                override fun editorReleased(event: EditorFactoryEvent) = editorClosed(event.editor)
            },
            this,
        )
        editors.eventMulticaster.addDocumentListener(
            object : DocumentListener {
                override fun documentChanged(event: DocumentEvent) {
                    documents[event.document]?.edited()
                }
            },
            this,
        )
        worker = scope.launch(Dispatchers.IO) { indexCopy.use { work() } }
        editors.allEditors.forEach(::editorOpened)
        requestAll()
    }

    fun status(root: String): RootStatus? {
        val repository = GitRepositoryManager.getInstance(project).repositories.find { it.root.path == root } ?: return null
        val base = store.active(root, repository.currentBranchName) ?: return null
        val state = roots[root]?.takeIf { it.base == base } ?: return RootStatus(base, null, false, 0)
        return RootStatus(base, state.resolution, state.isPaused, state.files.size)
    }

    fun isComparing(file: VirtualFile): Boolean = rootOf("${file.path}/")?.commit != null

    fun differences(editor: Editor): List<Difference> = documents[editor.document]?.differences.orEmpty()

    fun basePicked(repository: GitRepository) {
        hurry = true
        if (store.active(repository.root.path, repository.currentBranchName) == null) {
            // Off means off now, not when the worker gets to it.
            roots = roots - repository.root.path
            show()
        }
        request(repository, Due.BASE)
    }

    fun settingsChanged() {
        retarget()
        documents.values.forEach { it.repaint() }
        DiffBaseService.getInstance(project).showEverywhere()
    }

    override fun dispose() {
        isDisposed = true
        worker.cancel()
        documents.values.forEach(Disposer::dispose)
        documents.clear()
        changes = TreeChanges.NONE
    }

    // Finding out what is due

    private fun request(repository: GitRepository, what: Due) = request(repository.root.path, what)

    private fun request(root: String, what: Due) {
        due.merge(root, what, ::maxOf)
        wakeUp.trySend(Unit)
    }

    private fun repositoryChanged(repository: GitRepository) {
        request(repository, Due.BASE)
        // A submodule that moved to another commit is a changed file of the root around it.
        roots.keys.filter { repository.root.path.startsWith("$it/") }.forEach { request(it, Due.FILES) }
    }

    private fun requestAll() {
        GitRepositoryManager.getInstance(project).repositories.forEach { request(it, Due.BASE) }
        // Roots that went away have to go from the tree as well.
        roots.keys.forEach { request(it, Due.BASE) }
    }

    private fun filesChanged(events: List<VFileEvent>) {
        val roots = roots
        // Changing a parent with "gt track" touches nothing else in the repository.
        val folders = roots.values.filter { it.recordFolder != null }
        for (event in events) {
            if (folders.isEmpty()) break
            if (!StackRecords.isRecord(event.path.substringAfterLast('/'))) continue
            folders.filter { it.recordFolder == event.path.substringBeforeLast('/') }.forEach { request(it.root.path, Due.BASE) }
        }

        val waiting = roots.keys.filterTo(HashSet()) { !due.containsKey(it) }
        val ignored = IgnoredFiles(project)
        for (path in events.asSequence().flatMap(::paths)) {
            if (waiting.isEmpty()) return
            val root = roots.keys.filter { path.startsWith("$it/") }.maxByOrNull { it.length } ?: continue
            // A build writes thousands of files that Git ignores.
            if (root !in waiting || path.startsWith("$root/.git/") || path in ignored) continue
            waiting -= root
            request(root, Due.FILES)
        }
    }

    /** A move or a rename changes two places, which can be in different roots. */
    private fun paths(event: VFileEvent): Sequence<String> = when {
        event is VFileMoveEvent -> sequenceOf(event.oldPath, event.newPath)
        event is VFilePropertyChangeEvent && event.isRename -> sequenceOf(event.oldPath, event.newPath)
        else -> sequenceOf(event.path)
    }

    /** What the IDE knows about ignored files. It may lag behind, and then Git runs once more than needed. */
    private class IgnoredFiles(project: Project) {
        private val changes = ChangeListManager.getInstance(project)
        private val folders = HashMap<String, Boolean>()

        operator fun contains(path: String): Boolean =
            folders.getOrPut(path.substringBeforeLast('/')) { isIgnored(path.substringBeforeLast('/'), true) } || isIgnored(path, false)

        private fun isIgnored(path: String, isFolder: Boolean) = changes.isIgnoredFile(VcsUtil.getFilePath(path, isFolder))
    }

    // The background worker

    private suspend fun work() {
        var pause = EVENT_PAUSE
        for (signal in wakeUp) {
            // Git operations and builds send events in bursts, and big repositories need a longer rest.
            if (!hurry) delay(pause)
            hurry = false
            isWorking = true
            try {
                val took = measureTime { updateRoots(due.keys.toList()) }
                pause = maxOf(EVENT_PAUSE, took * 2)
            } catch (e: CancellationException) {
                // Git throws this too, for a command that was stopped. Only our own end is the end.
                currentCoroutineContext().ensureActive()
                LOG.info("Stopped while looking for changes", e)
            } catch (e: Exception) {
                LOG.error("Can't work out the changes", e)
            } finally {
                isWorking = false
            }
        }
    }

    private suspend fun updateRoots(paths: List<String>) {
        val repositories = GitRepositoryManager.getInstance(project).repositories.associateBy { it.root.path }
        for (path in paths) {
            val what = due.remove(path) ?: continue
            val previous = roots[path]
            val next = repositories[path]?.let { update(it, what, previous) }
            withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) {
                // The user may have switched the base off or picked another one in the meantime.
                if (isDisposed || next != null && store.active(path, next.branch) != next.base) return@withContext
                roots = if (next == null) roots - path else roots + (path to next)
                show()
            }
        }
    }

    private fun update(repository: GitRepository, what: Due, previous: Root?): Root? {
        val root = repository.root
        val git = GitCli(project, root)
        val branch = repository.currentBranchName
        if (branch != null) followRename(repository, git, branch)
        val base = store.active(root.path, branch) ?: return null
        val isSameBase = previous != null && previous.base == base && previous.branch == branch
        // Git moves HEAD for every commit it replays. A base that jumps along with it helps nobody. The branch
        // itself stays where it was until the rebase is over, and so does what is worked out from there.
        val tip = repository.rebasedTip
        val dependsOnTip = base == Base.StackParent || base is Base.Branch && base.mode == Base.Mode.FORK
        val isPaused = tip != null && dependsOnTip
        val canKeep = isSameBase && what == Due.FILES && previous.commit != null && previous.isPaused == isPaused
        val resolution = if (canKeep) previous.resolution
        else BaseResolver(git, repository.commonDir, tip ?: "HEAD").resolve(base, branch)
        val recordFolder = if (base == Base.StackParent) repository.commonDir.invariantSeparatorsPathString else null
        fun result(resolution: Resolution, files: List<ChangedFile>) = Root(root, branch, base, resolution, files, isPaused, recordFolder)
        if (resolution !is Resolution.Found) return result(resolution, emptyList())
        return try {
            result(resolution, ChangedFiles.load(git, resolution.commit, indexCopy))
        } catch (e: VcsException) {
            LOG.info("Can't list the changes in ${root.path}", e)
            // The last list is better than none. Without one, "0 files" would be a lie.
            if (previous?.commit == resolution.commit) result(resolution, previous.files)
            else result(Resolution.Missing("Git could not compare the files with ${resolution.label}."), emptyList())
        }
    }

    /**
     * Git writes a rename into the log of the branch, so this also finds one made in a terminal, or while
     * the project was closed. It only looks when a remembered branch is gone and the current one is new.
     */
    private fun followRename(repository: GitRepository, git: GitCli, branch: String) {
        val root = repository.root.path
        val remembered = store.branches(root)
        if (branch in remembered) return
        val gone = remembered - repository.branches.localBranches.mapTo(HashSet()) { it.name } - ""
        if (gone.isEmpty()) return
        val log = git.read(GitCommand.REF_LOG, "show", "--format=%gs", Base.LOCAL_PREFIX + branch, "--") ?: return
        val from = log.lineSequence().mapNotNull { RENAMED.find(it)?.groupValues?.get(1) }.find { it in gone } ?: return
        store.rename(root, from, branch)
    }

    // Showing the result, on the EDT

    private fun show() {
        retarget()
        if (!showChanges()) project.messageBus.syncPublisher(DiffBaseListener.TOPIC).diffBaseChanged()
    }

    private fun retarget() {
        for ((document, diff) in documents) diff.compareWith(FileDocumentManager.getInstance().getFile(document)?.let(::target))
    }

    /** True if there was something new for the tree. */
    private fun showChanges(): Boolean {
        val live = documents.values.mapNotNull { diff -> diff.differs?.let { diff.path to it } }.toMap()
        val entries = roots.values.flatMap { state ->
            val commit = state.commit ?: return@flatMap emptyList()
            val reverted = live.filterValues { !it }.keys.mapTo(HashSet()) { it.composed }
            val listed = if (reverted.isEmpty()) state.files else state.files.filter { "${state.root.path}/${it.path}".composed !in reverted }
            val edited = live.filterValues { it }.keys.filter { rootOf(it) == state }
                .map { it.removePrefix("${state.root.path}/") }.filter { state[it] == null }
                .map { ChangedFile(it, FileState.CHANGED, it) }
            (listed + edited).map { TreeChanges.Entry(state.root.path, commit, it) }
        }
        val next = TreeChanges(entries)
        if (next == changes) return false
        changes = next
        DiffBaseService.getInstance(project).showEverywhere()
        return true
    }

    /** Nested roots each have their own files, so the longest path wins. */
    private fun rootOf(path: String): Root? {
        val root = GitRepositoryManager.getInstance(project).repositories.map { it.root.path }
            .filter { path.startsWith("$it/") }.maxByOrNull { it.length }
        return roots[root]
    }

    private fun target(file: VirtualFile): Target? {
        val state = rootOf(file.path) ?: return null
        val path = file.path.removePrefix("${state.root.path}/")
        return Target(state.root, state.commit ?: return null, path, state[path])
    }

    private fun editorOpened(editor: Editor) {
        if (editor.project != project || editor.editorKind != EditorKind.MAIN_EDITOR || editor !is EditorEx) return
        val document = editor.document
        val file = FileDocumentManager.getInstance().getFile(document)?.takeIf { it.isInLocalFileSystem } ?: return
        val diff = documents.getOrPut(document) {
            DocumentDiff(project, scope, file, document, ::showChanges).also { it.compareWith(target(file)) }
        }
        diff.add(editor)
    }

    private fun editorClosed(editor: Editor) {
        val diff = documents[editor.document] ?: return
        diff.remove(editor)
        if (!diff.isUnused) return
        documents -= editor.document
        Disposer.dispose(diff)
        if (diff.differs != null) showChanges()
    }

    companion object {
        private val LOG = logger<DiffBaseSession>()
        private val EVENT_PAUSE = 300.milliseconds
        private val RENAMED = Regex("^Branch: renamed refs/heads/(\\S+) to refs/heads/")
    }
}
