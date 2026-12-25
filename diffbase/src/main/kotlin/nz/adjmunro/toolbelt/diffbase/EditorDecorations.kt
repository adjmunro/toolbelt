package nz.adjmunro.toolbelt.diffbase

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
import com.intellij.openapi.util.Key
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

    private data class Place(val offset: Int, val isAbove: Boolean) {
        constructor(inlay: Inlay<*>) : this(inlay.offset, inlay.placement == Inlay.Placement.ABOVE_LINE)
    }

    private class Mark(val style: Style, val highlighter: RangeHighlighter)

    /** Everything that belongs to one difference. The editor moves it along with the text around it. */
    private class Block(val marks: List<Mark>, val ghost: Inlay<GhostRenderer>?) {
        /** Where it is now, or null for one with nothing to show. */
        val offset: Int? get() = marks.firstOrNull()?.highlighter?.startOffset ?: ghost?.offset
    }

    private var shown = Decorations(emptyList(), emptyList())
    private var blocks: List<Block> = emptyList()
    private var caretRow: RangeHighlighter? = null

    init {
        editor.caretModel.addCaretListener(
            object : CaretListener {
                override fun caretPositionChanged(event: CaretEvent) = showCaretRow()
            },
            this,
        )
        editor.scrollingModel.addVisibleAreaListener(
            VisibleAreaListener { if (it.oldRectangle?.width != it.newRectangle.width) updateOutdated() },
            this,
        )
    }

    fun show(decorations: Decorations) {
        if (editor.isDisposed) return
        // Without this, ghost lines that come or go above the visible part push the code up or down.
        EditorScrollingPositionKeeper.perform(editor, false) {
            shown = decorations
            showBlocks()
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
        if (editor.isDisposed) return
        // This doesn't go through show(), which needs the settings. They are gone when the plugin is unloaded.
        EditorScrollingPositionKeeper.perform(editor, false) {
            for (block in blocks) for (mark in block.marks) mark.highlighter.dispose()
            editor.inlayModel.execute(blocks.size > BATCH_SIZE) { for (block in blocks) block.ghost?.let(Disposer::dispose) }
            blocks = emptyList()
            caretRow?.dispose()
        }
    }

    /**
     * An edit moves most blocks and changes one or two. The editor has already moved them, so each is looked
     * up by where it is now, and only what differs is replaced. With thousands of differences, replacing all
     * of them would block typing for most of a second.
     */
    private fun showBlocks() {
        val look = Look()
        val old = HashMap<Int, Block>()
        val stale = ArrayList<Block>()
        for (block in blocks) block.offset?.let { offset -> old.put(offset, block)?.let(stale::add) }

        val plans = shown.differences.mapIndexed { i, difference -> plan(difference, shown.ghosts.getOrNull(i).orEmpty(), look) }
        val next = arrayOfNulls<Block>(plans.size)
        val missing = ArrayList<Int>()
        plans.forEachIndexed { i, plan ->
            val offset = plan.offset
            val block = offset?.let(old::get)
            if (block != null && plan.isShownBy(block)) {
                next[i] = block
                old -= offset
            } else {
                missing += i
            }
        }
        stale += old.values
        // A difference that only partly changed keeps the rest, most of all its old lines, whose height would jump.
        val spareMarks = HashMap<Pair<TextRange, Style>, RangeHighlighter>()
        val spareGhosts = HashMap<Place, Inlay<GhostRenderer>>()
        for (block in stale) {
            for (mark in block.marks) {
                val isTaken = !mark.highlighter.isValid || spareMarks.putIfAbsent(mark.highlighter.textRange to mark.style, mark.highlighter) != null
                if (isTaken) mark.highlighter.dispose()
            }
            val ghost = block.ghost ?: continue
            if (!ghost.isValid || spareGhosts.putIfAbsent(Place(ghost), ghost) != null) Disposer.dispose(ghost)
        }
        editor.inlayModel.execute(missing.size > BATCH_SIZE || stale.size > BATCH_SIZE) {
            val reused = missing.associateWith { i ->
                val plan = plans[i]
                spareGhosts[plan.place]?.takeIf { it.renderer.isLike(plan.ghost, look.showWords) }?.also { spareGhosts -= plan.place }
            }
            spareGhosts.values.forEach(Disposer::dispose)
            for (i in missing) {
                val plan = plans[i]
                next[i] = Block(
                    plan.marks.map { (range, style) -> Mark(style, spareMarks.remove(range to style) ?: add(range, style)) },
                    reused[i] ?: if (plan.ghost.isEmpty()) null else add(plan.place, GhostRenderer(plan.ghost, look.showWords)),
                )
            }
        }
        spareMarks.values.forEach(RangeHighlighter::dispose)
        blocks = next.map { it!! }
        // A new font changes the measurements of the ones that stayed.
        updateOutdated()
    }

    /** The colours and settings that apply to all blocks. */
    private inner class Look {
        private val settings = DiffBaseSettings.getInstance().state
        val showWords = settings.wordHighlights
        val newLine = lineStyle(DiffColors.NEW_LINE)
        val changedLine = lineStyle(DiffColors.CHANGED_LINE)
        val word = style(DiffColors.CHANGED_WORD, WORD_LAYER, HighlighterTargetArea.EXACT_RANGE).copy(stripe = null)
        val oldLine = style(DiffColors.OLD_LINE, LINE_LAYER, HighlighterTargetArea.EXACT_RANGE).copy(background = null)
            .takeIf { settings.scrollbarMarks }

        private fun lineStyle(key: TextAttributesKey): Style =
            style(key, LINE_LAYER, HighlighterTargetArea.LINES_IN_RANGE).let { if (settings.scrollbarMarks) it else it.copy(stripe = null) }
    }

    /** What a block should consist of. */
    private class Plan(val marks: List<Pair<TextRange, Style>>, val ghost: List<GhostLine>, val place: Place, val showWords: Boolean) {
        val offset: Int? = marks.firstOrNull()?.first?.startOffset ?: place.offset.takeIf { ghost.isNotEmpty() }

        fun isShownBy(block: Block): Boolean {
            if (block.marks.size != marks.size || (block.ghost == null) != ghost.isEmpty()) return false
            for (i in marks.indices) {
                val (range, style) = marks[i]
                val mark = block.marks[i]
                if (!mark.highlighter.isValid || mark.style != style || mark.highlighter.textRange != range) return false
            }
            return block.ghost == null ||
                block.ghost.isValid && Place(block.ghost) == place && block.ghost.renderer.isLike(ghost, showWords)
        }
    }

    private fun plan(difference: Difference, ghost: List<GhostLine>, look: Look): Plan {
        val document = editor.document
        val lines = difference.lines
        val marks = ArrayList<Pair<TextRange, Style>>()
        if (lines.isEmpty) look.oldLine?.let { marks += document.lines(lines.first, lines.first + 1) to it }
        var start = 0
        while (start < lines.count) {
            val isNew = difference.styles[start].isNew
            var end = start + 1
            while (end < lines.count && difference.styles[end].isNew == isNew) end++
            marks += document.lines(lines.first + start, lines.first + end) to (if (isNew) look.newLine else look.changedLine)
            start = end
        }
        if (look.showWords) for (style in difference.styles) for (word in style.words) marks += word to look.word
        // A new split or colour scheme can come between an edit and its comparison.
        marks.removeIf { (range, _) -> range.endOffset > document.textLength }
        // Lines deleted from the end of the file have no line to sit above.
        val isAbove = lines.first < document.lineCount
        val place = Place(if (isAbove) document.getLineStartOffset(lines.first) else document.textLength, isAbove)
        return Plan(marks, ghost, place, look.showWords)
    }

    private fun add(place: Place, renderer: GhostRenderer): Inlay<GhostRenderer>? {
        val properties = InlayProperties().showAbove(place.isAbove).relatesToPrecedingText(!place.isAbove).priority(GHOST_PRIORITY)
        return editor.inlayModel.addBlockElement(place.offset, properties, renderer)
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
        if (style.layer == LINE_LAYER) {
            highlighter.isGreedyToRight = true
            highlighter.putUserData(LINE_BACKGROUND, style.background)
        }
        return highlighter
    }

    private fun style(key: TextAttributesKey, layer: Int, area: HighlighterTargetArea): Style {
        val attributes = DiffColors.attributes(editor.colorsScheme, key)
        return Style(attributes.backgroundColor, attributes.errorStripeColor, layer, area)
    }

    private fun updateOutdated() {
        val measures = GhostRenderer.measures(editor)
        for (block in blocks) block.ghost?.let { if (it.isValid && it.renderer.isOutdated(measures)) it.update() }
    }

    /** The highlighted lines cover the caret's row, so this puts it back in a matching shade. */
    private fun showCaretRow() {
        val document = editor.document
        val line = editor.caretModel.logicalPosition.line
        val range = if (line < document.lineCount) document.lines(line, line + 1) else null
        val scheme = editor.colorsScheme
        val background = if (range == null || !editor.settings.isCaretRowShown) null else lineBackground(range)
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

    /** Asks the editor, which finds it at once. The differences may be from before the last edit. */
    private fun lineBackground(line: TextRange): Color? {
        var background: Color? = null
        editor.markupModel.processRangeHighlightersOverlappingWith(line.startOffset, line.endOffset) { highlighter ->
            val covers = highlighter.startOffset <= line.startOffset && line.endOffset <= highlighter.endOffset
            if (covers) background = highlighter.getUserData(LINE_BACKGROUND)
            background == null
        }
        return background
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
        private val LINE_BACKGROUND = Key.create<Color>("toolbelt.diffbase.line")
    }
}
