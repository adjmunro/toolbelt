package dev.toolbelt.diffbase

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.application.readAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.highlighter.EditorHighlighter
import com.intellij.openapi.editor.highlighter.EditorHighlighterFactory
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.progress.coroutineToIndicator
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.text.StringUtilRt
import com.intellij.openapi.vcs.impl.ContentRevisionCache
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.vcsUtil.VcsUtil
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What a document is compared with. [change] is null for a file that is the same on disk and in the base. */
data class Target(val root: VirtualFile, val commit: String, val path: String, val change: ChangedFile?)

/**
 * Keeps the differences of one open document up to date and shows them in its editors.
 *
 * Fields belong to the EDT. The comparison runs in the background on a snapshot, and its result is dropped
 * if the document or the target has moved on in the meantime.
 */
class DocumentDiff(
    private val project: Project,
    private val scope: CoroutineScope,
    private val file: VirtualFile,
    private val document: Document,
    /** Told when [differs] changes. */
    private val onLiveChange: () -> Unit,
) : Disposable {
    private sealed interface BaseText {
        data class Text(val text: String) : BaseText

        data object NoFile : BaseText

        /** Binary, too large or not on this machine. */
        data object Skipped : BaseText
    }

    private class Result(val decorations: Decorations, val differs: Boolean?)

    private val editors = HashMap<Editor, EditorDecorations>()
    private var target: Target? = null
    private var job: Job? = null

    // Only the running job uses these, and there is one at a time.
    @Volatile private var loaded: Pair<Any, BaseText>? = null

    var differences: List<Difference> = emptyList()
        private set
    private var decorations = Decorations(emptyList(), emptyList())

    /** Whether unsaved edits make the file differ from the base, or null when what is on disk decides. */
    var differs: Boolean? = null
        private set

    /** The file can move while it is open. */
    val path: String get() = file.path

    val isUnused: Boolean get() = editors.isEmpty()

    /** False while a comparison is due or running. */
    val isSettled: Boolean get() = job?.isActive != true

    fun add(editor: EditorEx) {
        editors.getOrPut(editor) { EditorDecorations(editor).also { Disposer.register(this, it) } }.show(decorations)
    }

    fun remove(editor: Editor) {
        editors.remove(editor)?.let(Disposer::dispose)
    }

    /** Null switches this document off at once. */
    fun compareWith(newTarget: Target?) {
        target = newTarget
        if (newTarget == null) {
            job?.cancel()
            apply(Result(Decorations(emptyList(), emptyList()), null))
        } else {
            compare(Duration.ZERO)
        }
    }

    fun edited() {
        if (target != null) compare(TYPING_PAUSE)
    }

    fun repaint() = editors.values.forEach { it.repaint() }

    override fun dispose() {
        job?.cancel()
        editors.clear()
    }

    private fun compare(pause: Duration) {
        val target = target ?: return
        val previous = job
        previous?.cancel()
        job = scope.launch(Dispatchers.Default) {
            previous?.join()
            delay(pause)
            val stamp = document.modificationStamp
            val text = document.immutableCharSequence
            val result = compute(target, text, FileDocumentManager.getInstance().isDocumentUnsaved(document))
            withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) {
                if (document.modificationStamp == stamp && this@DocumentDiff.target == target) apply(result)
            }
        }
    }

    private suspend fun compute(target: Target, text: CharSequence, isUnsaved: Boolean): Result {
        val nothing = Result(Decorations(emptyList(), emptyList()), null)
        val settings = DiffBaseSettings.getInstance().state
        // Most open files are not changed at all. They cost nothing until someone types in them.
        if (target.change == null && !isUnsaved || !settings.fits(text.length)) return nothing
        val base = when (val base = withContext(Dispatchers.IO) { base(target) }) {
            is BaseText.Text -> base.text
            BaseText.NoFile -> null
            BaseText.Skipped -> return nothing
        }
        val differences = coroutineToIndicator { LineDiff.compute(base, text, it) } ?: return nothing
        val isListed = target.change != null
        // A rename is a change even when the text is back to what it was.
        val isRenamed = isListed && target.change.basePath != target.path
        val differs = differences.isNotEmpty().takeIf { isUnsaved && !isRenamed && it != isListed }
        return Result(Decorations(differences, ghosts(base, differences, settings)), differs)
    }

    private fun base(target: Target): BaseText {
        if (target.change?.state == FileState.ADDED) return BaseText.NoFile
        val path = target.change?.basePath ?: target.path
        val key = listOf(target.root, target.commit, path, file.charset, DiffBaseSettings.getInstance().state.maxFileSizeKb)
        loaded?.let { (loadedKey, text) -> if (loadedKey == key) return text }
        return load(target, path).also { loaded = key to it }
    }

    private fun load(target: Target, path: String): BaseText {
        // Git ignores a file that isn't listed and that the base doesn't have. If it is listed, the base is
        // there but a partial clone lacks it, and calling all of it new would be wrong.
        val bytes = GitCli(project, target.root).content(target.commit, path) ?: return BaseText.Skipped
        if (GitLfs.isPointer(bytes)) return BaseText.Skipped
        if (!DiffBaseSettings.getInstance().state.fits(bytes.size)) return BaseText.Skipped
        // With the file's own encoding, which is what the IDE's diffs and gutter markers do.
        val text = ContentRevisionCache.getAsString(bytes, VcsUtil.getFilePath(file), null) ?: return BaseText.Skipped
        if ('\u0000' in text) return BaseText.Skipped
        return BaseText.Text(StringUtilRt.convertLineSeparators(text))
    }

    private suspend fun ghosts(base: String?, differences: List<Difference>, settings: DiffBaseSettings.Data): List<List<GhostLine>> {
        if (!settings.ghostLines || base == null || differences.all { it.old.isEmpty() }) return emptyList()
        val highlighter = highlighter()?.apply { setText(base) }
        return differences.map { difference -> difference.old.map { GhostLine.of(it, highlighter) } }
    }

    private suspend fun highlighter(): EditorHighlighter? = readAction {
        if (!file.isValid || project.isDisposed) null
        else EditorHighlighterFactory.getInstance().createEditorHighlighter(file, EditorColorsManager.getInstance().globalScheme, project)
    }

    private fun apply(result: Result) {
        differences = result.decorations.differences
        decorations = result.decorations
        for (view in editors.values) view.show(result.decorations)
        if (differs == result.differs) return
        differs = result.differs
        onLiveChange()
    }

    companion object {
        /** Long enough to skip most keystrokes in a burst, short enough to feel immediate. */
        private val TYPING_PAUSE = 150.milliseconds
    }
}
