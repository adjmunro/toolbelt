package dev.toolbelt.diffbase

import com.intellij.openapi.Disposable
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.InlayProperties
import com.intellij.openapi.editor.colors.EditorColors
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.editor.event.CaretEvent
import com.intellij.openapi.editor.event.CaretListener
import com.intellij.openapi.editor.event.VisibleAreaListener
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.ex.util.EditorScrollingPositionKeeper
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.TextRange
import java.awt.Color

/** What to show in an editor. [ghosts] has the old lines of each difference, or is empty when they are off. */
class Decorations(val differences: List<Difference>, val ghosts: List<List<GhostLine>>)

/**
 * Shows the differences in one editor. Everything here runs on the EDT.
 *
 * It uses the editor's own markup rather than the document's, because the document's also shows up in diff
 * windows and previews.
 */
class EditorDecorations(private val editor: EditorEx) : Disposable {
    private data class Style(val background: Color?, val stripe: Color?, val layer: Int, val area: HighlighterTargetArea)

    private data class Place(val offset: Int, val isAbove: Boolean)

    private var shown = Decorations(emptyList(), emptyList())
    private var highlighters: Map<Pair<TextRange, Style>, RangeHighlighter> = emptyMap()
    private var ghosts: List<Inlay<GhostRenderer>> = emptyList()
    private var caretRow: RangeHighlighter? = null

    init {
        editor.caretModel.addCaretListener(
            object : CaretListener {
                override fun caretPositionChanged(event: CaretEvent) = showCaretRow()
            },
            this,
        )
        editor.scrollingModel.addVisibleAreaListener(
            VisibleAreaListener { if (it.oldRectangle?.width != it.newRectangle.width) ghosts.updateOutdated() },
            this,
        )
    }

    fun show(decorations: Decorations) {
        if (editor.isDisposed) return
        // Without this, ghost lines that come or go above the visible part push the code up or down.
        EditorScrollingPositionKeeper.perform(editor, false) {
            shown = decorations
            showHighlighters()
            showGhosts()
            showCaretRow()
        }
    }

    /** Paints everything again, after the colours changed. */
    fun repaint() {
        val decorations = shown
        show(Decorations(emptyList(), emptyList()))
        show(decorations)
    }

    override fun dispose() {
        if (!editor.isDisposed) show(Decorations(emptyList(), emptyList()))
    }

    private fun showHighlighters() {
        val settings = DiffBaseSettings.getInstance().state
        val newLine = style(DiffColors.NEW_LINE, LINE_LAYER, HighlighterTargetArea.LINES_IN_RANGE)
        val changedLine = style(DiffColors.CHANGED_LINE, LINE_LAYER, HighlighterTargetArea.LINES_IN_RANGE)
        val oldLine = style(DiffColors.OLD_LINE, LINE_LAYER, HighlighterTargetArea.EXACT_RANGE).copy(background = null)
        val word = style(DiffColors.CHANGED_WORD, WORD_LAYER, HighlighterTargetArea.EXACT_RANGE).copy(stripe = null)

        val wanted = LinkedHashSet<Pair<TextRange, Style>>()
        for (difference in shown.differences) {
            val lines = difference.lines
            if (lines.isEmpty) {
                if (settings.scrollbarMarks) wanted += editor.document.lines(lines.first, lines.first + 1) to oldLine
                continue
            }
            var start = 0
            while (start < lines.count) {
                val isNew = difference.styles[start].isNew
                var end = start + 1
                while (end < lines.count && difference.styles[end].isNew == isNew) end++
                val range = editor.document.lines(lines.first + start, lines.first + end)
                wanted += range to (if (isNew) newLine else changedLine).let { if (settings.scrollbarMarks) it else it.copy(stripe = null) }
                start = end
            }
            if (settings.wordHighlights) difference.styles.flatMapTo(wanted) { style -> style.words.map { it to word } }
        }

        // A new split or colour scheme can come between an edit and its comparison.
        wanted.removeIf { (range, _) -> range.endOffset > editor.document.textLength }

        // An edit usually leaves most of them where they should be. Replacing those would make the editor flicker.
        val kept = highlighters.filter { (key, highlighter) ->
            key in wanted && highlighter.isValid && highlighter.textRange == key.first
        }
        for ((key, highlighter) in highlighters) if (key !in kept) highlighter.dispose()
        highlighters = wanted.associateWith { kept[it] ?: add(it.first, it.second) }
    }

    private fun add(range: TextRange, style: Style): RangeHighlighter {
        val attributes = TextAttributes().apply { backgroundColor = style.background }
        val highlighter = editor.markupModel.addRangeHighlighter(range.startOffset, range.endOffset, style.layer, attributes, style.area)
        if (style.stripe != null) {
            highlighter.setErrorStripeMarkColor(style.stripe)
            // Thin marks leave the errors and warnings visible.
            highlighter.isThinErrorStripeMark = true
        }
        // A line typed at the end of a new block belongs to it, even before the next comparison says so.
        if (style.layer == LINE_LAYER) highlighter.isGreedyToRight = true
        return highlighter
    }

    private fun style(key: TextAttributesKey, layer: Int, area: HighlighterTargetArea): Style {
        val attributes = DiffColors.attributes(editor.colorsScheme, key)
        return Style(attributes.backgroundColor, attributes.errorStripeColor, layer, area)
    }

    private fun showGhosts() {
        val showWords = DiffBaseSettings.getInstance().state.wordHighlights
        val document = editor.document
        val wanted = shown.differences.zip(shown.ghosts).filter { (_, lines) -> lines.isNotEmpty() }
        val old = ghosts.filter { it.isValid }.groupBy { Place(it.offset, it.placement == Inlay.Placement.ABOVE_LINE) }
        val next = ArrayList<Inlay<GhostRenderer>>()
        val missing = ArrayList<Pair<Place, GhostRenderer>>()
        for ((difference, lines) in wanted) {
            // Lines deleted from the end of the file have no line to sit above.
            val isAbove = difference.lines.first < document.lineCount
            val place = Place(if (isAbove) document.getLineStartOffset(difference.lines.first) else document.textLength, isAbove)
            val kept = old[place]?.find { it.renderer.lines == lines && it.renderer.showWords == showWords }
            if (kept == null) missing += place to GhostRenderer(lines, showWords)
            else next += kept
        }
        val stale = ghosts - next.toSet()
        editor.inlayModel.execute(missing.size + stale.size > BATCH_SIZE) {
            stale.forEach(Disposer::dispose)
            for ((place, renderer) in missing) {
                val properties = InlayProperties().showAbove(place.isAbove).relatesToPrecedingText(!place.isAbove).priority(GHOST_PRIORITY)
                editor.inlayModel.addBlockElement(place.offset, properties, renderer)?.let { next += it }
            }
        }
        ghosts = next
        // A new font or scheme changes the measurements of the ones that stayed.
        ghosts.updateOutdated()
    }

    private fun List<Inlay<GhostRenderer>>.updateOutdated() {
        for (ghost in this) if (ghost.isValid && ghost.renderer.isOutdated(editor)) ghost.update()
    }

    /** The highlighted lines cover the caret's row, so this puts it back in a matching shade. */
    private fun showCaretRow() {
        val document = editor.document
        val line = editor.caretModel.logicalPosition.line
        val range = if (line < document.lineCount) document.lines(line, line + 1) else null
        val scheme = editor.colorsScheme
        // The highlighters have moved along with any edit since the last comparison. The differences have not.
        val background = if (range == null || !editor.settings.isCaretRowShown) null else highlighters.entries.find { (key, highlighter) ->
            key.second.layer == LINE_LAYER && highlighter.isValid &&
                highlighter.startOffset <= range.startOffset && range.endOffset <= highlighter.endOffset
        }?.key?.second?.background
        val color = background?.let { DiffColors.onCaretRow(it, scheme, scheme.getColor(EditorColors.CARET_ROW_COLOR)) }
        val current = caretRow
        if (current != null && current.isValid && color != null && current.textRange == range &&
            current.getTextAttributes(scheme)?.backgroundColor == color
        ) return
        current?.dispose()
        caretRow = if (range == null || color == null) null else editor.markupModel.addRangeHighlighter(
            range.startOffset, range.endOffset, CARET_ROW_LAYER, TextAttributes().apply { backgroundColor = color },
            HighlighterTargetArea.LINES_IN_RANGE,
        )
    }

    private fun Document.lines(first: Int, end: Int): TextRange {
        if (textLength == 0) return TextRange.EMPTY_RANGE
        // A pure deletion at the end of the file points one line past the last one.
        return TextRange(getLineStartOffset(first.coerceAtMost(lineCount - 1)), getLineEndOffset((end - 1).coerceAtMost(lineCount - 1)))
    }

    companion object {
        // Above the caret's row and below usages, warnings and the selection, which must win.
        private const val LINE_LAYER = HighlighterLayer.CARET_ROW + 1
        private const val CARET_ROW_LAYER = HighlighterLayer.CARET_ROW + 2
        private const val WORD_LAYER = HighlighterLayer.CARET_ROW + 3

        /** Next to the code. Usage counts and author hints above the same line stay on top of old lines. */
        private const val GHOST_PRIORITY = 10_000
        private const val BATCH_SIZE = 50
    }
}
