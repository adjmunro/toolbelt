package nz.adjmunro.toolbelt.brackets

import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.VisualPosition
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.openapi.editor.markup.CustomHighlighterRenderer
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.util.ui.JBUI
import java.awt.Graphics
import java.awt.Rectangle
import nz.adjmunro.toolbelt.brackets.BracketColors.withOpacity

/**
 * Draws the guide for one scope, from below its first line to its closing bracket, at the first line's
 * indent. It reads the live text for each visible line instead of storing segments, so a guide never
 * crosses text that was typed since the last scan.
 */
class GuideRenderer private constructor(private val depth: Int) : CustomHighlighterRenderer {
    override fun paint(editor: Editor, highlighter: RangeHighlighter, g: Graphics) {
        if (!PlatformGuides.takesGuides(editor) || !highlighter.isValid) return
        val settings = BracketsSettings.getInstance().state
        val active = settings.activeGuide && EditorScope.of(editor)?.activeGuide === highlighter
        if (!active && (!settings.passiveGuides || isStickyLine(editor))) return

        val guide = Geometry.of(editor, highlighter) ?: return
        val clip = g.clipBounds ?: Rectangle(0, 0, Int.MAX_VALUE, Int.MAX_VALUE)
        val width = JBUI.scale(if (active) 2 else 1)
        if (guide.x + width < clip.x || guide.x > clip.x + clip.width) return
        val first = maxOf(guide.firstLine, editor.yToVisualLine(clip.y))
        val last = minOf(guide.lastLine, editor.yToVisualLine(clip.y + clip.height))
        if (last < first) return
        val lines = guide.logicalLines(first, last)

        g.color = BracketColors.color(editor.colorsScheme, depth).withOpacity(if (active) ACTIVE_OPACITY else PASSIVE_OPACITY)
        // Runs of free lines are filled in one go, which also covers block inlays between them.
        var runStart = -1
        for (line in first..last) {
            if (guide.isFree(line, lines?.let { it.first + line - first })) {
                if (runStart < 0) runStart = editor.visualLineToYRange(line - 1)[1]
            } else if (runStart >= 0) {
                val runEnd = editor.visualLineToYRange(line - 1)[1]
                g.fillRect(guide.x, runStart, width, runEnd - runStart)
                runStart = -1
            }
        }
        if (runStart >= 0) g.fillRect(guide.x, runStart, width, editor.visualLineToYRange(last)[1] - runStart)
    }

    // The sticky lines panel repaints header lines out of place, where passive guides would be noise. The IDE's
    // own guides leave them out too. Only this internal method tells a renderer it is painting that panel.
    private fun isStickyLine(editor: Editor): Boolean = (editor as? EditorImpl)?.isStickyLinePainting == true

    /** Where a guide runs, in visual lines, so folded text takes no space and wrapped text takes more. */
    private class Geometry(val editor: Editor, val column: Int, val x: Int, val firstLine: Int, val lastLine: Int) {
        private val document = editor.document
        private val text = document.charsSequence
        private val tabSize = tabSize(editor)

        /**
         * The document line of each visual line, or null if folds or soft wraps are in the way. This runs on
         * every repaint, and mapping lines one by one took milliseconds for a full screen.
         */
        fun logicalLines(first: Int, last: Int): IntRange? {
            val from = document.getLineNumber(offsetOf(first))
            val to = document.getLineNumber(offsetOf(last))
            // Folds only ever make the document's side longer, so without soft wraps equal lengths prove there are none.
            if (to - from != last - first) return null
            val wraps = editor.softWrapModel.getSoftWrapsForRange(document.getLineStartOffset(from), document.getLineEndOffset(to))
            return if (wraps.isEmpty()) from..to else null
        }

        /** Whether the guide can pass this line without touching its text. */
        fun isFree(visualLine: Int, logicalLine: Int?): Boolean {
            val line = logicalLine ?: run {
                val start = offsetOf(visualLine)
                editor.softWrapModel.getSoftWrap(start)?.let { return it.indentInColumns > column }
                document.getLineNumber(start)
            }
            val lineStart = document.getLineStartOffset(line)
            val lineEnd = document.getLineEndOffset(line)
            val content = Indents.contentStart(text, lineStart, lineEnd)
            return content == lineEnd || Indents.columns(text, lineStart, content, tabSize) > column
        }

        private fun offsetOf(visualLine: Int): Int = editor.visualPositionToOffset(VisualPosition(visualLine, 0))

        companion object {
            fun of(editor: Editor, highlighter: RangeHighlighter): Geometry? {
                val document = editor.document
                val text = document.charsSequence
                val start = highlighter.startOffset
                if (editor.foldingModel.isOffsetCollapsed(start)) return null
                val firstLine = editor.offsetToVisualLine(document.getLineEndOffset(document.getLineNumber(start)), false) + 1
                val lastLine = editor.offsetToVisualLine(highlighter.endOffset, false)
                if (lastLine < firstLine) return null

                val lineStart = document.getLineStartOffset(document.getLineNumber(start))
                val content = Indents.contentStart(text, lineStart, document.getLineEndOffset(document.getLineNumber(start)))
                val column = Indents.columns(text, lineStart, content, tabSize(editor))
                return Geometry(editor, column, editor.offsetToXY(content).x, firstLine, lastLine)
            }

            private fun tabSize(editor: Editor): Int = editor.settings.getTabSize(editor.project)
        }
    }

    companion object {
        private const val PASSIVE_OPACITY = 35
        private const val ACTIVE_OPACITY = 90

        private val byDepth = Array(BracketColors.COUNT, ::GuideRenderer)

        fun of(depth: Int): GuideRenderer = byDepth[depth % BracketColors.COUNT]

        /** Repaints the strip a guide covers. */
        fun repaint(editor: Editor, highlighter: RangeHighlighter) {
            if (!highlighter.isValid) return
            val guide = Geometry.of(editor, highlighter) ?: return
            val top = editor.visualLineToY(guide.firstLine - 1)
            val bottom = editor.visualLineToYRange(guide.lastLine)[1]
            editor.contentComponent.repaint(guide.x, top, JBUI.scale(2), bottom - top)
        }
    }
}
