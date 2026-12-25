package nz.adjmunro.toolbelt.expectactual

import com.intellij.openapi.Disposable
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.externalSystem.service.project.manage.ProjectDataImportListener
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModuleRootEvent
import com.intellij.openapi.roots.ModuleRootListener
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileContentChangeEvent
import com.intellij.openapi.vfs.newvfs.events.VFileCreateEvent
import com.intellij.openapi.vfs.newvfs.events.VFileDeleteEvent
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.openapi.vfs.newvfs.events.VFileMoveEvent
import com.intellij.platform.ide.progress.withBackgroundProgress
import com.intellij.platform.util.progress.reportSequentialProgress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.milliseconds

/** What the tool window shows. [rows] stay on screen while something else is going on. */
data class ExpectActualState(val phase: Phase, val rows: List<ExpectRow> = emptyList()) {
    enum class Phase { INDEXING, SYNCING, NOT_SYNCED, SCANNING, CANCELLED, READY }
}

/**
 * The tool window's data. [run] keeps it fresh and is only active while the window is visible. In between,
 * the listeners just note which files changed.
 */
internal class ExpectActualModel(
    val project: Project,
    parent: Disposable,
    private val scanner: ExpectScanner = ExpectScanner(project),
) {
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val changed = ConcurrentHashMap.newKeySet<VirtualFile>()

    @Volatile
    private var rescan = true

    /** The user stopped a scan. Edits don't start it again, only a refresh does. */
    @Volatile
    private var cancelled = false

    @Volatile
    private var syncing = false

    // Only changed by update(), which never runs twice at once.
    @Volatile
    private var graph: SourceSetGraph? = null
    private var rowsByFile: Map<VirtualFile, List<ExpectRow>> = emptyMap()

    private val mutableState = MutableStateFlow(ExpectActualState(ExpectActualState.Phase.SCANNING))
    val state: StateFlow<ExpectActualState> = mutableState.asStateFlow()

    init {
        val connection = project.messageBus.connect(parent)
        connection.subscribe(VirtualFileManager.VFS_CHANGES, object : BulkFileListener {
            // Only now does the project still know where a folder that is about to go belongs.
            override fun before(events: List<VFileEvent>) = events.filter { it is VFileDeleteEvent || it is VFileMoveEvent }.forEach(::onFolderEvent)
            override fun after(events: List<VFileEvent>) = events.forEach(::onFileEvent)
        })
        connection.subscribe(ModuleRootListener.TOPIC, object : ModuleRootListener {
            // update() compares the source sets, so an unrelated change costs nothing more.
            override fun rootsChanged(event: ModuleRootEvent) = wakeUp()
        })
        connection.subscribe(DumbService.DUMB_MODE, object : DumbService.DumbModeListener {
            override fun exitDumbMode() = wakeUp()
        })
        connection.subscribe(ProjectDataImportListener.TOPIC, object : ProjectDataImportListener {
            override fun onImportStarted(projectPath: String?) = setSyncing(true)
            override fun onImportFinished(projectPath: String?) = setSyncing(false)
            override fun onImportFailed(projectPath: String?, t: Throwable) = setSyncing(false)
        })
        EditorFactory.getInstance().eventMulticaster.addDocumentListener(object : DocumentListener {
            override fun documentChanged(event: DocumentEvent) {
                FileDocumentManager.getInstance().getFile(event.document)?.let(::onFileChanged)
            }
        }, parent)
    }

    /** Scans everything again, also after the user cancelled a scan. */
    fun refresh() {
        cancelled = false
        rescan = true
        wakeUp()
    }

    /** Updates now and after every change, until cancelled. */
    suspend fun run() {
        while (true) {
            update()
            wake.receive()
            delay(PAUSE)
        }
    }

    /** One pass: everything the first time, then only what the changed files affect. */
    suspend fun update() {
        if (syncing) return publish(ExpectActualState.Phase.SYNCING)
        // The scan waits for smart mode by itself. This only tells the user why nothing happens.
        if (DumbService.isDumb(project)) publish(ExpectActualState.Phase.INDEXING)

        val current = scanner.graph()
        if (current.isEmpty) {
            graph = null
            rowsByFile = emptyMap()
            return publish(ExpectActualState.Phase.NOT_SYNCED)
        }
        if (cancelled) return publish(ExpectActualState.Phase.CANCELLED)

        // Taken out before the scan, so a file that changes during it is not lost.
        val files = changed.toList().onEach(changed::remove)
        val everything = rescan || current !== graph || files.size > MANY_FILES
        rescan = false
        var done = false
        try {
            if (everything) {
                publish(ExpectActualState.Phase.SCANNING)
                rowsByFile = scanAll()
            } else if (files.isNotEmpty()) {
                rowsByFile = rowsByFile + scanner.rows(affectedBy(files))
            }
            done = true
        } catch (e: CancellationException) {
            // The window was hidden, or the user stopped the progress bar. Only the second leaves us running.
            currentCoroutineContext().ensureActive()
            cancelled = true
            return publish(ExpectActualState.Phase.CANCELLED)
        } finally {
            if (!done) {
                changed += files
                rescan = rescan || everything
            }
        }
        graph = current
        rowsByFile = rowsByFile.filterValues { it.isNotEmpty() }
        publish(ExpectActualState.Phase.READY)
    }

    private suspend fun scanAll(): Map<VirtualFile, List<ExpectRow>> =
        withBackgroundProgress(project, "Finding expect declarations", cancellable = true) {
            val files = scanner.filesWithExpects()
            reportSequentialProgress(files.size.coerceAtLeast(1)) { reporter ->
                scanner.rows(files) { reporter.itemStep() }
            }
        }

    /** The files whose rows a change in [files] can alter: expects there, and expects whose actuals are or were there. */
    private suspend fun affectedBy(files: List<VirtualFile>): Set<VirtualFile> {
        val names = files.flatMapTo(HashSet()) { scanner.names(it) }
        val affected = LinkedHashSet(files)
        rowsByFile.filterValues { rows ->
            rows.any { row -> row.fqName in names || row.cells.values.any { it.actual?.virtualFile in files } }
        }.keys.let(affected::addAll)
        return affected
    }

    private fun publish(phase: ExpectActualState.Phase) {
        val rows = rowsByFile.values.flatten()
            .sortedWith(compareBy({ it.gradleProject }, { it.sourceSet }, { it.path }, { it.line }))
        mutableState.value = ExpectActualState(phase, rows)
    }

    private fun setSyncing(value: Boolean) {
        syncing = value
        wakeUp()
    }

    private fun onFileEvent(event: VFileEvent) {
        // Saving writes what the document listener has already seen.
        if (event is VFileContentChangeEvent && event.isFromSave) return
        val file = event.file ?: return
        if (file.isDirectory) onFolderEvent(event) else onFileChanged(file)
    }

    /**
     * A folder can bring or take any number of files, so it means a full scan. A build makes folders all the
     * time, so only those in the source sets count. A new source root arrives as a change of the project model.
     */
    private fun onFolderEvent(event: VFileEvent) {
        if (event is VFileCreateEvent && event.isEmptyDirectory) return
        val folder = event.file?.takeIf { it.isValid && it.isDirectory } ?: return
        val index = ProjectFileIndex.getInstance(project)
        if (!index.isInSourceContent(folder) || graph?.get(index.getModuleForFile(folder)) == null) return
        rescan = true
        wakeUp()
    }

    private fun onFileChanged(file: VirtualFile) {
        if (file.extension != "kt") return
        changed += file
        wakeUp()
    }

    private fun wakeUp() {
        wake.trySend(Unit)
    }

    private companion object {
        val PAUSE = 400.milliseconds

        /** After a branch switch, one full scan is cheaper than working out what each file affects. */
        const val MANY_FILES = 50
    }
}
