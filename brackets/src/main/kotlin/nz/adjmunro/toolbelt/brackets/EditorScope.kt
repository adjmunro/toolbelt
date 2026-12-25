package nz.adjmunro.toolbelt.brackets

import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.TextRange
import java.awt.Point
import java.awt.Rectangle
import nz.adjmunro.toolbelt.brackets.BracketColors.withOpacity

/**
 * What depends on one editor's caret: the active guide and restrained mode's fading. Moving the caret
 * costs a binary search, and only a change of scope touches the screen. Nothing here restarts the daemon.
 */
class EditorScope(private val editor: Editor) {
    val platformGuides = PlatformGuides(editor)

    var activeGuide: RangeHighlighter? = null
        private set

    // Only brackets on screen, plus a margin, get a fading highlighter. A caret move out of a function may
    // change the state of every bracket in the file, and the off-screen ones can wait until they show.
    private var faded = HighlighterLayer.EMPTY
    private var scopeStart = 0
    private var scopeEnd = Int.MAX_VALUE
    private var covered: Covered? = null

    /** The text that has its fading. [area] is set if long lines made that less than whole lines. */
    private class Covered(val ranges: List<TextRange>, val area: Rectangle?)

    /** Call on the EDT when the caret moved. [document] must match the document's current text. */
    fun caretMoved(document: ShownDocument, settings: BracketsSettings.Data) {
        val offset = editor.caretModel.offset
        updateActiveGuide(document, if (settings.activeGuide) document.model.guideAt(offset) else -1)
        if (!settings.restrained) return
        val scopes = document.model.scopes
        val scope = scopes.innermostAt(offset)
        val start = if (scope < 0) 0 else scopes.outerStarts[scope]
        val end = if (scope < 0) Int.MAX_VALUE else scopes.outerEnds[scope]
        if (start == scopeStart && end == scopeEnd) return
        scopeStart = start
        scopeEnd = end
        fade(document, settings)
    }

    /** Call when the text or the settings changed. For new colours, call [clearFading] first. */
    fun refresh(document: ShownDocument, settings: BracketsSettings.Data) {
        if (!settings.restrained) clearFading()
        scopeStart = -1
        caretMoved(document, settings)
    }

    fun scrolled(document: ShownDocument, settings: BracketsSettings.Data) {
        if (!settings.restrained) return
        val covered = covered
        val stillCovered = when {
            covered == null -> false
            covered.area != null -> covered.area.contains(editor.scrollingModel.visibleArea)
            else -> covered.ranges.single().contains(editor.calculateVisibleRange())
        }
        if (!stillCovered) fade(document, settings)
    }

    fun clear() {
        activeGuide = null
        clearFading()
    }

    private fun updateActiveGuide(document: ShownDocument, index: Int) {
        val guide = if (index in 0 until document.guides.size) document.guides[index] else null
        val old = activeGuide
        if (guide === old) return
        activeGuide = guide
        old?.let { GuideRenderer.repaint(editor, it) }
        guide?.let { GuideRenderer.repaint(editor, it) }
    }

    private fun fade(document: ShownDocument, settings: BracketsSettings.Data) {
        val near = nearScreen()
        covered = near
        val brackets = document.model.brackets
        val target = Ranges.Builder()
        for (range in near.ranges) {
            for (index in brackets.firstFrom(range.startOffset) until brackets.size) {
                val start = brackets.starts[index]
                if (start >= range.endOffset) break
                if (start !in scopeStart until scopeEnd) target.add(start, brackets.ends[index], brackets.styles[index])
            }
        }
        val attributes = Array(BracketColors.COUNT) {
            TextAttributes().apply {
                foregroundColor = BracketColors.color(editor.colorsScheme, it).withOpacity(settings.fadedOpacity)
            }
        }
        faded = faded.changeTo(target.build(), FadePainter(attributes)).layer
    }

    private fun nearScreen(): Covered {
        val visible = editor.calculateVisibleRange()
        if (visible.length <= MAX_WHOLE_LINES_LENGTH) {
            val from = maxOf(0, visible.startOffset - visible.length)
            val to = minOf(editor.document.textLength, visible.endOffset + visible.length)
            return Covered(listOf(TextRange(from, to)), null)
        }
        // A line can be the whole file, as in minified JSON, and the visible range always holds whole lines, even
        // soft-wrapped ones. Take the part of each row that can be seen.
        val screen = editor.scrollingModel.visibleArea
        val area = Rectangle(maxOf(0, screen.x - screen.width), screen.y, screen.width * 3, screen.height)
        val ranges = ArrayList<TextRange>()
        for (line in editor.yToVisualLine(area.y)..editor.yToVisualLine(area.y + area.height)) {
            val y = editor.visualLineToY(line)
            val from = maxOf(offsetAt(area.x, y), ranges.lastOrNull()?.endOffset ?: 0)
            val to = minOf(offsetAt(area.x + area.width, y) + 1, editor.document.textLength)
            if (from < to) ranges += TextRange(from, to)
        }
        return Covered(ranges, area)
    }

    private fun offsetAt(x: Int, y: Int): Int = editor.visualPositionToOffset(editor.xyToVisualPosition(Point(x, y)))

    fun clearFading() {
        faded = faded.changeTo(Ranges.EMPTY, FadePainter(emptyArray())).layer
        covered = null
    }

    private inner class FadePainter(private val attributes: Array<TextAttributes>) : HighlighterLayer.Painter {
        override fun create(start: Int, end: Int, style: Int): RangeHighlighter = editor.markupModel
            .addRangeHighlighter(start, end, BracketsService.LAYER + 1, attributes[style], HighlighterTargetArea.EXACT_RANGE)

        // Only an internal API sets attributes in place. This runs on the EDT, so no frame shows the gap.
        override fun restyle(highlighter: RangeHighlighter, style: Int): RangeHighlighter {
            val replacement = create(highlighter.startOffset, highlighter.endOffset, style)
            remove(highlighter)
            return replacement
        }

        override fun remove(highlighter: RangeHighlighter) = editor.markupModel.removeHighlighter(highlighter)
    }

    companion object {
        /** In characters. Several times what a screen of ordinary code holds. */
        private const val MAX_WHOLE_LINES_LENGTH = 20_000

        private val KEY = Key.create<EditorScope>("nz.adjmunro.toolbelt.brackets.scope")

        fun of(editor: Editor): EditorScope? = editor.getUserData(KEY)

        fun getOrCreate(editor: Editor): EditorScope =
            of(editor) ?: EditorScope(editor).also { editor.putUserData(KEY, it) }

        /** Undoes everything done to [editor]. */
        fun remove(editor: Editor) {
            val scope = of(editor) ?: return
            editor.putUserData(KEY, null)
            scope.clear()
            scope.platformGuides.restore()
        }
    }
}
