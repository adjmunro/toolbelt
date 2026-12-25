package nz.adjmunro.toolbelt.blame

import com.intellij.dvcs.repo.VcsRepositoryManager
import com.intellij.dvcs.repo.VcsRepositoryMappingListener
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.InlayProperties
import com.intellij.openapi.editor.event.CaretEvent
import com.intellij.openapi.editor.event.CaretListener
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.editor.ex.FoldingListener
import com.intellij.openapi.editor.ex.FoldingModelEx
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerEvent
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vcs.FileStatusListener
import com.intellij.openapi.vcs.FileStatusManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.impl.status.widget.StatusBarWidgetsManager
import com.intellij.util.concurrency.annotations.RequiresEdt
import git4idea.repo.GitRepository
import git4idea.repo.GitRepositoryChangeListener
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.VisibleForTesting
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

/**
 * Follows the caret of the project's selected editor, and keeps the inlay and the status bar text up to date.
 * One per project. All state is on the EDT.
 */
@Service(Service.Level.PROJECT)
class BlameController(private val project: Project, private val scope: CoroutineScope) : Disposable {
    /** The caret line's blame as shown now. The status bar widget follows this. */
    data class Shown(val blame: LineBlame, val text: String)

    private val shownFlow = MutableStateFlow<Shown?>(null)
    val shown: StateFlow<Shown?> = shownFlow.asStateFlow()

    private val updates = MutableSharedFlow<Unit>(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val annotations = project.service<BlameAnnotations>()
    private var inlay: Inlay<BlameInlayRenderer>? = null
    private var started = false
    private var hasReportedFailure = false

    // Events seen, and the last of them that has its final answer on screen.
    private val requested = AtomicLong()
    @Volatile
    private var answered = 0L
    @Volatile
    private var isLoading = false

    /** Whether the text could still change without another event. */
    @get:VisibleForTesting
    internal val isPending: Boolean get() = requested.get() != answered

    /** Folding events come from each editor, so this is only for the one shown at the last refresh. */
    private var foldingListener: Disposable? = null
    private var foldingEditor: Editor? = null

    /**
     * The document shown at the last refresh. Events from others are ignored, not only to save work: each
     * event restarts the pause, so a console that keeps printing would hold up the blame for good.
     */
    @Volatile
    private var document: Document? = null

    /** Called once per project, by [BlameStartup]. */
    fun start() {
        if (started) return
        started = true
        listen()
        scope.launch {
            updates.collectLatest {
                delay(CARET_DEBOUNCE)
                val retries = NOT_READY_RETRIES.iterator()
                while (true) {
                    val request = requested.get()
                    val settled = tryRefresh()
                    if (settled && !isLoading || !settled && !retries.hasNext()) answered = request
                    // Once settled, wake each minute so that "5 minutes ago" does not go stale.
                    delay(if (!settled && retries.hasNext()) retries.next() else 1.minutes)
                }
            }
        }
        scope.launch(Dispatchers.EDT) {
            service<OptionKey>().held.collect { render() }
        }
        updateSoon()
    }

    private fun listen() {
        val multicaster = EditorFactory.getInstance().eventMulticaster
        multicaster.addCaretListener(object : CaretListener {
            override fun caretPositionChanged(event: CaretEvent) {
                if (event.editor.project != project || event.editor.editorKind != EditorKind.MAIN_EDITOR) return
                if (event.caret != event.editor.caretModel.primaryCaret) return
                // Leave nothing behind on the old line while waiting for the caret to settle.
                if (event.editor == inlay?.editor && event.oldPosition.line != event.newPosition.line) removeInlay()
                updateSoon()
            }

            // Either can make another caret the primary one, without moving any.
            override fun caretAdded(event: CaretEvent) = caretCountChanged(event)
            override fun caretRemoved(event: CaretEvent) = caretCountChanged(event)

            private fun caretCountChanged(event: CaretEvent) {
                if (event.editor.document == document) updateSoon()
            }
        }, this)
        multicaster.addDocumentListener(object : DocumentListener {
            override fun documentChanged(event: DocumentEvent) {
                if (event.document == document) updateSoon()
            }
        }, this)

        val bus = project.messageBus.connect(this)
        bus.subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
            override fun selectionChanged(event: FileEditorManagerEvent) = updateSoon()
        })
        // Commit, amend, rebase, checkout, in the IDE or outside it.
        bus.subscribe(GitRepository.GIT_REPO_CHANGE, GitRepositoryChangeListener { updateSoon() })
        bus.subscribe(VcsRepositoryManager.VCS_REPOSITORY_MAPPING_UPDATED, VcsRepositoryMappingListener { updateSoon() })
        FileStatusManager.getInstance(project).addFileStatusListener(object : FileStatusListener {
            override fun fileStatusesChanged() = updateSoon()
            override fun fileStatusChanged(virtualFile: VirtualFile) = updateSoon()
        }, this)

        ApplicationManager.getApplication().messageBus.connect(this).subscribe(BlameSettings.CHANGED, Runnable { applyChange() })
        BlameFeature.onToggle(this) {
            applyChange()
            project.service<StatusBarWidgetsManager>().updateWidget(BlameWidgetFactory::class.java)
        }
    }

    /** One failure must not end the loop in [start], which would leave the blame dead until a restart. */
    private suspend fun tryRefresh(): Boolean = try {
        withContext(Dispatchers.EDT) { refresh() }
    } catch (e: CancellationException) {
        currentCoroutineContext().ensureActive()
        // Something inside was cancelled, not this loop.
        false
    } catch (e: Exception) {
        if (!hasReportedFailure) LOG.error("Could not update the blame", e)
        hasReportedFailure = true
        true
    }

    private fun updateSoon() {
        requested.incrementAndGet()
        updates.tryEmit(Unit)
    }

    /** A switch in the settings takes effect at once, not after the pause used for the caret. */
    private fun applyChange() {
        if (ApplicationManager.getApplication().isDispatchThread) refresh()
        updateSoon()
    }

    /** Returns false while the IDE is still comparing the document with HEAD. */
    @RequiresEdt
    private fun refresh(): Boolean {
        if (project.isDisposed) return true
        val editor = currentEditor()
        document = editor?.document
        isLoading = false
        listenToFolding(editor)
        val file = editor?.let { FileDocumentManager.getInstance().getFile(it.document) }
        if (!BlameFeature.isEnabled) {
            annotations.cancelAllLoads()
            annotations.forgetFailures()
            show(null, LineBlame.Nothing)
            return true
        }
        annotations.cancelWaitingLoads(except = file)
        if (editor == null || file == null) {
            show(null, LineBlame.Nothing)
            return true
        }

        val blame = annotations.blame(editor.document, editor.caretModel.primaryCaret.logicalPosition.line)
        show(editor, blame)
        if (blame == LineBlame.NotLoaded) {
            isLoading = true
            annotations.load(file) { updateSoon() }
        }
        return blame != LineBlame.NotReady
    }

    /** Folding or unfolding the caret's line moves its visible end, often without a caret event. */
    private fun listenToFolding(editor: Editor?) {
        if (editor == foldingEditor) return
        foldingListener?.let { Disposer.dispose(it) }
        foldingListener = null
        foldingEditor = editor
        val model = editor?.foldingModel as? FoldingModelEx ?: return
        val listener = Disposer.newDisposable(this, "Toolbelt blame folding")
        foldingListener = listener
        model.addListener(object : FoldingListener {
            override fun onFoldProcessingEnd() = updateSoon()
        }, listener)
    }

    private fun currentEditor(): Editor? =
        FileEditorManager.getInstance(project).selectedTextEditor?.takeIf { !it.isDisposed && it.editorKind == EditorKind.MAIN_EDITOR }

    private fun show(editor: Editor?, blame: LineBlame) {
        val text = text(blame)
        shownFlow.value = text?.let { Shown(blame, it) }
        if (editor == null || text == null || !BlameSettings.getInstance().state.inline) removeInlay()
        else showInlay(editor, text)
    }

    /** Same line, new wording. Used when ⌥ goes down or up. */
    private fun render() {
        val shown = shownFlow.value ?: return
        val text = text(shown.blame) ?: return
        shownFlow.value = shown.copy(text = text)
        inlay?.takeIf { it.isValid }?.setText(text)
    }

    private fun text(blame: LineBlame): String? {
        val settings = BlameSettings.getInstance().state
        return BlameText.format(blame, settings, relativeDates = settings.relativeDates != service<OptionKey>().held.value)
    }

    private fun showInlay(editor: Editor, text: String) {
        val offset = visibleLineEnd(editor, editor.caretModel.primaryCaret.logicalPosition.line)
        val document = editor.document
        val current = inlay
        if (current != null && current.isValid && current.editor == editor &&
            document.getLineNumber(current.offset) == document.getLineNumber(offset)
        ) {
            current.setText(text)
            return
        }
        removeInlay()
        val properties = InlayProperties()
            .relatesToPrecedingText(true)
            // Last of the hints on the line. The editor negates this to sort, and MIN_VALUE has no negative.
            .priority(Int.MIN_VALUE + 1)
            // Otherwise a long text drops onto a visual line of its own, and the code below jumps as the caret
            // moves. Always set, because it cannot change later when soft wraps are turned on, and because the
            // editor puts hints without it first, whatever their priority.
            .disableSoftWrapping(true)
        inlay = editor.inlayModel.addAfterLineEndElement(
            offset,
            properties,
            BlameInlayRenderer(text) { shownFlow.value?.blame is LineBlame.Committed },
        )
    }

    /**
     * Where [line] ends on screen. When its end is inside a collapsed region, that is the end of the last line
     * folded into the same row, because the editor does not paint a hint inside the region. The text there is
     * still about the caret's own line.
     */
    private fun visibleLineEnd(editor: Editor, line: Int): Int {
        val document = editor.document
        var end = document.getLineEndOffset(line)
        while (true) {
            val fold = editor.foldingModel.getCollapsedRegionAtOffset(end) ?: return end
            val next = document.getLineEndOffset(document.getLineNumber(fold.endOffset))
            if (next <= end) return end
            end = next
        }
    }

    private fun Inlay<BlameInlayRenderer>.setText(text: String) {
        if (renderer.text == text) return
        renderer.text = text
        update()
    }

    private fun removeInlay() {
        inlay?.let { Disposer.dispose(it) }
        inlay = null
    }

    override fun dispose() {
        document = null
        removeInlay()
    }

    companion object {
        val CARET_DEBOUNCE = 100.milliseconds
        private val LOG = logger<BlameController>()

        /**
         * The IDE loads HEAD's text soon after the first edit to a file. Its "done" callback is internal API,
         * so look again a few times instead.
         */
        private val NOT_READY_RETRIES = listOf(50, 100, 200, 400, 800, 1600, 3200).map { it.milliseconds }
    }
}

class BlameStartup : ProjectActivity {
    override suspend fun execute(project: Project) {
        project.service<BlameController>().start()
    }
}
