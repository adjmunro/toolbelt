package nz.adjmunro.toolbelt.bongocat

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.ControlFlowException
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.editor.ex.util.EditorUtil
import com.intellij.openapi.util.Disposer
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly

/** The cats now on screen. EDT only. Holds nothing for an editor whose cat has gone. */
@Service
internal class BongoCats(private val scope: CoroutineScope) : Disposable {
    private val cats = HashMap<Editor, BongoCat>()
    private var loading: Job? = null
    private var broken = false

    /** Null until the pictures have been read. A cat that is early draws nothing, and is repainted when they arrive. */
    var art: CatArt? = null
        private set

    /** Milliseconds. Not the wall clock, which can jump. Only tests change it. */
    var now: () -> Long = { System.nanoTime() / 1_000_000 }

    init {
        BongoCatFeature.onToggle(this) { enabled ->
            UIUtil.invokeLaterIfNeeded { if (enabled) broken = false else clear() }
        }
    }

    fun keyTyped(editor: Editor) = guarded {
        if (editor.editorKind != EditorKind.MAIN_EDITOR || editor.isOneLineMode || editor.isDisposed) return@guarded
        if (loading == null) load()
        cats.getOrPut(editor) { newCat(editor) }.keyTyped()
    }

    fun remove(editor: Editor) {
        cats[editor]?.let(Disposer::dispose)
    }

    @TestOnly
    fun catIn(editor: Editor): BongoCat? = cats[editor]

    /** Runs [action] so that a bug in the cat can't get in the way of typing. The first one ends the show. */
    fun guarded(action: () -> Unit) {
        if (broken) return
        try {
            action()
        } catch (e: Throwable) {
            // The platform's way of calling something off, not a bug.
            if (e is ControlFlowException || e is CancellationException) throw e
            broken = true
            runCatching(::clear)
            logger<BongoCats>().error("The bongo cat broke. It stays away until it is switched off and on, or the IDE restarts", e)
        }
    }

    private fun newCat(editor: Editor): BongoCat {
        val cat = BongoCat(editor, this)
        Disposer.register(cat) { cats.remove(editor) }
        EditorUtil.disposeWithEditor(editor, cat)
        return cat
    }

    private fun load() {
        loading = scope.launch(Dispatchers.IO) {
            val result = runCatching(CatArt::load)
            withContext(Dispatchers.EDT) {
                guarded {
                    art = result.getOrThrow()
                    cats.values.forEach { it.repaint() }
                }
            }
        }
    }

    private fun clear() {
        cats.values.toList().forEach(Disposer::dispose)
        loading?.cancel()
        loading = null
        art = null
    }

    override fun dispose() = clear()

    companion object {
        fun getInstance(): BongoCats = service()
    }
}
