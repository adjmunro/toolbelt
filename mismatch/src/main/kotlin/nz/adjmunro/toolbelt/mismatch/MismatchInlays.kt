package nz.adjmunro.toolbelt.mismatch

import com.intellij.openapi.Disposable
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.InlayProperties
import com.intellij.openapi.editor.RangeMarker
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.editor.ex.util.EditorUtil
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import nz.adjmunro.toolbelt.core.FeatureToggleListener

/** Puts hints into editors and takes them out again. Use it on the EDT. */
object MismatchInlays {
    private val KEY = Key.create<EditorHints>("nz.adjmunro.toolbelt.mismatch.hints")

    /** Makes the editor show [hints] and nothing else. Hints that stay the same are not touched, so nothing flickers. */
    fun show(editor: Editor, hints: List<LineHint>) {
        if (editor.isDisposed) return
        val current = editor.getUserData(KEY)
        if (current == null && hints.isEmpty()) return
        val shown = current ?: EditorHints(editor).also { created ->
            editor.putUserData(KEY, created)
            EditorUtil.disposeWithEditor(editor, created)
            // Creates the service, so that there is something to dispose if the plugin goes before the editor.
            service<MismatchHintsOwner>()
            Disposer.register(created) { editor.putUserData(KEY, null) }
        }
        shown.update(hints)
    }

    fun clearAll() = EditorFactory.getInstance().allEditors.forEach { editor ->
        editor.getUserData(KEY)?.let(Disposer::dispose)
    }

    fun inlays(editor: Editor): List<Inlay<out MismatchRenderer>> =
        editor.inlayModel.getAfterLineEndElementsInRange(0, editor.document.textLength, MismatchRenderer::class.java)
}

/** Takes the hints out of every editor when the plugin unloads. */
@Service
class MismatchHintsOwner : Disposable {
    override fun dispose() = MismatchInlays.clearAll()
}

private class EditorHints(private val editor: Editor) : Disposable, DocumentListener {
    private class Shown(val inlay: Inlay<MismatchRenderer>, val markers: List<RangeMarker>)

    private var shown: List<Shown> = emptyList()
    private val noWrap: Boolean get() = editor.settings.isUseSoftWraps

    init {
        editor.document.addDocumentListener(this, this)
    }

    fun update(hints: List<LineHint>) {
        val document = editor.document
        // By line, not by offset: typing at the end of a line leaves the inlay a few characters behind.
        val old = shown.filter { it.inlay.isValid && it.inlay.properties.isSoftWrappingDisabled == noWrap }.groupByTo(HashMap()) { document.getLineNumber(it.inlay.offset) }
        val new = hints.map { hint ->
            val same = old[document.getLineNumber(hint.offset)]?.removeFirstOrNull()
            val markers = hint.ranges.map { document.createRangeMarker(it) }
            if (same != null) {
                same.inlay.renderer.update(same.inlay, hint)
                Shown(same.inlay, markers)
            } else {
                Shown(add(hint) ?: return@map null, markers)
            }
        }
        val kept = new.filterNotNull()
        val inlays = kept.mapTo(HashSet()) { it.inlay }
        for (hint in shown) {
            hint.markers.forEach(RangeMarker::dispose)
            if (hint.inlay !in inlays) Disposer.dispose(hint.inlay)
        }
        shown = kept
    }

    private fun add(hint: LineHint): Inlay<MismatchRenderer>? {
        val properties = InlayProperties()
            // So that Enter at the end of the line leaves the hint on it. "True" would send it to the next line.
            .relatesToPrecedingText(false)
            .priority(PRIORITY)
            // Otherwise a long hint drops onto a visual line of its own. Only set it when it matters: the editor puts
            // hints with this flag after all the others, whatever their priority.
            .disableSoftWrapping(noWrap)
        return editor.inlayModel.addAfterLineEndElement(hint.offset, properties, MismatchRenderer(hint))
    }

    /** New results take a moment. A hint whose code has been deleted can't wait for them, or it would sit on another line. */
    override fun documentChanged(event: DocumentEvent) {
        if (shown.isEmpty()) return
        val (kept, gone) = shown.partition { it.inlay.isValid && it.markers.any { marker -> marker.isValid && !marker.textRange.isEmpty } }
        if (gone.isEmpty()) return
        shown = kept
        for (hint in gone) {
            hint.markers.forEach(RangeMarker::dispose)
            Disposer.dispose(hint.inlay)
        }
    }

    override fun dispose() {
        for (hint in shown) {
            hint.markers.forEach(RangeMarker::dispose)
            Disposer.dispose(hint.inlay)
        }
        shown = emptyList()
    }

    companion object {
        /**
         * To the right of the IDE's own hints, which describe the code and have priority 0 or more, and to the
         * left of Git blame, which takes the lowest there is.
         */
        const val PRIORITY = -1000
    }
}

class MismatchToggleListener : FeatureToggleListener {
    override fun featureToggled(featureId: String, enabled: Boolean) {
        if (featureId != MismatchFeature.id) return
        if (enabled) MismatchSettings.rerunHighlighting() else MismatchInlays.clearAll()
    }
}
