package dev.toolbelt.diffbase

import com.intellij.dvcs.repo.Repository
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
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import git4idea.commands.GitCommand
import git4idea.repo.GitRepository
import git4idea.repo.GitRepositoryChangeListener
import git4idea.repo.GitRepositoryManager
import java.util.concurrent.ConcurrentHashMap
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
    ) {
        val commit: String? get() = (resolution as? Resolution.Found)?.commit
        val byPath: Map<String, ChangedFile> = files.associateBy { it.path }
    }

    private enum class Due { FILES, BASE }

    private val store = DiffBaseStore.getInstance(project)
    private val due = ConcurrentHashMap<String, Due>()
    private val wakeUp = Channel<Unit>(Channel.CONFLATED)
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
    private val liveChanges = HashMap<String, Boolean>()

    val isSettled: Boolean get() = due.isEmpty() && !isWorking && documents.values.all { it.isSettled }

    init {
        val connection = project.messageBus.connect(this)
        connection.subscribe(GitRepository.GIT_REPO_CHANGE, GitRepositoryChangeListener { request(it, Due.BASE) })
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
        worker = scope.launch(Dispatchers.IO) { work() }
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

    private fun requestAll() {
        GitRepositoryManager.getInstance(project).repositories.forEach { request(it, Due.BASE) }
        // Roots that went away have to go from the tree as well.
        roots.keys.forEach { request(it, Due.BASE) }
    }

    private fun filesChanged(events: List<VFileEvent>) {
        val waiting = roots.keys.filterTo(HashSet()) { !due.containsKey(it) }
        for (event in events) {
            if (waiting.isEmpty()) return
            val root = roots.keys.filter { event.path.startsWith("$it/") }.maxByOrNull { it.length } ?: continue
            if (event.path.startsWith("$root/.git/") || !waiting.remove(root)) continue
            request(root, Due.FILES)
        }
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
        // Git moves HEAD for every commit it replays. A base that jumps along with it helps nobody, so the
        // last good one stays until the rebase is over.
        val isPaused = repository.state == Repository.State.REBASING && isSameBase && previous.commit != null
        val resolution = if (isSameBase && (isPaused || what == Due.FILES)) previous.resolution
        else BaseResolver(git, repository.commonDir).resolve(base, branch)
        val files = when (resolution) {
            is Resolution.Missing -> emptyList()
            is Resolution.Found -> try {
                ChangedFiles.load(git, resolution.commit)
            } catch (e: VcsException) {
                // Another Git command may hold a lock, and its end brings the next event.
                LOG.info("Can't list the changes in ${root.path}", e)
                previous?.takeIf { it.commit == resolution.commit }?.files.orEmpty()
            }
        }
        return Root(root, branch, base, resolution, files, isPaused)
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
        val entries = roots.values.flatMap { state ->
            val commit = state.commit ?: return@flatMap emptyList()
            val listed = state.files.filter { liveChanges["${state.root.path}/${it.path}"] != false }
            val edited = liveChanges.filterValues { it }.keys.filter { rootOf(it) == state }
                .map { it.removePrefix("${state.root.path}/") }.filter { it !in state.byPath }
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
        return Target(state.root, state.commit ?: return null, path, state.byPath[path])
    }

    private fun editorOpened(editor: Editor) {
        if (editor.project != project || editor.editorKind != EditorKind.MAIN_EDITOR || editor !is EditorEx) return
        val document = editor.document
        val file = FileDocumentManager.getInstance().getFile(document)?.takeIf { it.isInLocalFileSystem } ?: return
        val diff = documents.getOrPut(document) {
            DocumentDiff(project, scope, file, document, ::liveChanged).also { it.compareWith(target(file)) }
        }
        diff.add(editor)
    }

    private fun editorClosed(editor: Editor) {
        val diff = documents[editor.document] ?: return
        diff.remove(editor)
        if (!diff.isUnused) return
        documents -= editor.document
        Disposer.dispose(diff)
        liveChanged(diff.path, null)
    }

    private fun liveChanged(path: String, differs: Boolean?) {
        if (liveChanges[path] == differs) return
        if (differs == null) liveChanges -= path else liveChanges[path] = differs
        showChanges()
    }

    companion object {
        private val LOG = logger<DiffBaseSession>()
        private val EVENT_PAUSE = 300.milliseconds
        private val RENAMED = Regex("^Branch: renamed refs/heads/(\\S+) to refs/heads/")
    }
}
