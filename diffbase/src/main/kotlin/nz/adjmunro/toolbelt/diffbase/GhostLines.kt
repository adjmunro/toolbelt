package nz.adjmunro.toolbelt.diffbase

import com.intellij.ide.ui.AntialiasingType
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorCustomElementRenderer
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.colors.EditorColorsScheme
import com.intellij.openapi.editor.colors.EditorFontType
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.editor.highlighter.EditorHighlighter
import com.intellij.openapi.editor.impl.FontInfo
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.util.TextRange
import com.intellij.util.ui.UIUtil
import java.awt.Font
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.font.FontRenderContext
import java.awt.geom.Rectangle2D
import kotlin.math.ceil

/** Part of an old line with one syntax colour. [range] is within the line. */
class SyntaxRun(val range: TextRange, val keys: Array<TextAttributesKey>)

/** An old line and its syntax colours, which are read once from a lexer that has seen the whole base file. */
class GhostLine(val line: OldLine, val syntax: List<SyntaxRun>) {
    // The syntax comes from the text around it, so the same line at another place can look different.
    override fun equals(other: Any?): Boolean = other is GhostLine && other.line.text == line.text &&
        other.line.words == line.words && other.syntax.size == syntax.size &&
        syntax.indices.all { syntax[it].range == other.syntax[it].range && syntax[it].keys.contentEquals(other.syntax[it].keys) }

    override fun hashCode(): Int = line.text.hashCode()

    companion object {
        private const val LONGEST = 2000

        fun of(old: OldLine, highlighter: EditorHighlighter?): GhostLine {
            // Generated files can have one enormous line, and nobody reads that much of it.
            val line = if (old.text.length <= LONGEST) old else {
                val shown = TextRange(0, LONGEST)
                old.copy(text = old.text.take(LONGEST) + "…", words = old.words.mapNotNull { shown.intersection(it) })
            }
            if (highlighter == null || line.text.isEmpty()) return GhostLine(line, emptyList())
            val whole = TextRange.from(line.start, line.text.length)
            val runs = ArrayList<SyntaxRun>()
            val iterator = highlighter.createIterator(line.start)
            while (!iterator.atEnd() && iterator.start < whole.endOffset) {
                val range = whole.intersection(TextRange(iterator.start, iterator.end))
                if (range != null && !range.isEmpty) runs += SyntaxRun(range.shiftLeft(line.start), iterator.textAttributesKeys)
                iterator.advance()
            }
            return GhostLine(line, runs)
        }
    }
}

/**
 * Paints old lines in one block between two real lines. A block has no text position, so the caret,
 * selection and folding never see it.
 */
class GhostRenderer(val lines: List<GhostLine>, val showWords: Boolean) : EditorCustomElementRenderer {
    /** The width the lines were wrapped at, or null when they run on like the code does. */
    private var layout: Layout? = null

    override fun calcWidthInPixels(inlay: Inlay<*>): Int = layout(inlay.editor).width

    override fun calcHeightInPixels(inlay: Inlay<*>): Int = layout(inlay.editor).rows.size * inlay.editor.lineHeight

    /** True when a resized or zoomed editor needs these lines measured again. */
    fun isOutdated(measures: Any): Boolean = layout?.let { it.key != measures } ?: false

    fun isLike(lines: List<GhostLine>, showWords: Boolean): Boolean = this.showWords == showWords && this.lines == lines

    override fun paint(inlay: Inlay<*>, g: Graphics2D, targetRegion: Rectangle2D, textAttributes: TextAttributes) {
        val editor = inlay.editor
        val scheme = editor.colorsScheme
        val lineBackground = DiffColors.attributes(scheme, DiffColors.OLD_LINE).backgroundColor
        val wordBackground = DiffColors.attributes(scheme, DiffColors.OLD_WORD).backgroundColor
        val hint = g.getRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, AntialiasingType.getKeyForCurrentScope(true))
        if (lineBackground != null) {
            g.color = lineBackground
            // The whole width of the editor, like the highlighted lines around it.
            g.fill(Rectangle2D.Double(0.0, targetRegion.y, maxOf(editor.contentComponent.width.toDouble(), targetRegion.maxX), targetRegion.height))
        }
        val clip = g.clipBounds
        var y = targetRegion.y
        for (row in layout(editor).rows) {
            if (clip == null || y < clip.maxY && y + editor.lineHeight > clip.minY) {
                for (piece in row) {
                    val x = targetRegion.x + piece.x
                    if (piece.isWord && wordBackground != null) {
                        g.color = wordBackground
                        g.fill(Rectangle2D.Double(x, y, piece.width, editor.lineHeight.toDouble()))
                    }
                    g.color = piece.attributes?.foregroundColor ?: scheme.defaultForeground
                    g.font = piece.font
                    g.drawString(piece.text, x.toFloat(), (y + editor.ascent).toFloat())
                }
            }
            y += editor.lineHeight
        }
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, hint)
    }

    private fun layout(editor: Editor): Layout {
        val key = LayoutKey.of(editor)
        layout?.takeIf { it.key == key }?.let { return it }
        val fonts = FontInfo.getFontRenderContext(editor.contentComponent)
        val rows = lines.flatMap { wrap(pieces(it, editor, fonts), key.wrapWidth, fonts) }
        val width = rows.maxOf { row -> row.lastOrNull()?.let { it.x + it.width } ?: 0.0 }
        // An inlay needs some width to be painted at all, and an old line can be empty.
        return Layout(key, rows, ceil(width).toInt().coerceAtLeast(1)).also { layout = it }
    }

    private fun pieces(ghost: GhostLine, editor: Editor, fonts: FontRenderContext): List<Piece> {
        val text = ghost.line.text
        val words = if (showWords) ghost.line.words else emptyList()
        val cuts = sortedSetOf(0, text.length)
        for (run in ghost.syntax) cuts += listOf(run.range.startOffset, run.range.endOffset)
        for (word in words) cuts += listOf(word.startOffset, word.endOffset)
        for (i in text.indices) if (text[i] == '\t') cuts += listOf(i, i + 1)

        val scheme = editor.colorsScheme
        val tabSize = editor.settings.getTabSize(editor.project).coerceAtLeast(1)
        val pieces = ArrayList<Piece>()
        var column = 0
        var x = 0.0
        var run = 0
        for ((start, end) in cuts.zipWithNext()) {
            while (run < ghost.syntax.size && ghost.syntax[run].range.endOffset <= start) run++
            val attributes = ghost.syntax.getOrNull(run)?.takeIf { it.range.startOffset <= start }?.let { merge(it.keys, scheme) }
            val shown = if (text[start] == '\t') " ".repeat(tabSize - column % tabSize) else text.substring(start, end)
            val font = font(shown, attributes, scheme)
            val width = width(shown, font, fonts)
            pieces += Piece(shown, x, width, font, attributes, words.any { it.startOffset <= start && end <= it.endOffset })
            column += shown.length
            x += width
        }
        return pieces
    }

    /** Breaks at the last character that fits. Old code is there to be compared, not to be laid out nicely. */
    private fun wrap(pieces: List<Piece>, wrapWidth: Int?, fonts: FontRenderContext): List<List<Piece>> {
        if (wrapWidth == null) return listOf(pieces)
        val rows = arrayListOf(ArrayList<Piece>())
        var x = 0.0
        for (piece in pieces) {
            var rest: Piece = piece
            while (x + rest.width > wrapWidth) {
                val room = wrapWidth - x
                val narrower = (1..rest.text.length).toList()
                    .binarySearch { if (width(rest.text.substring(0, it), rest.font, fonts) <= room) -1 else 1 }
                // The search never finds an exact match, so this is where the first prefix that is too wide starts.
                val fits = (-narrower - 1).coerceAtLeast(if (x == 0.0) 1 else 0)
                if (fits > 0) rows.last() += rest.part(0, fits, x, fonts)
                rows += ArrayList<Piece>()
                x = 0.0
                rest = rest.part(fits, rest.text.length, 0.0, fonts)
            }
            if (rest.text.isNotEmpty()) rows.last() += rest.copy(x = x)
            x += rest.width
        }
        if (rows.size > 1 && rows.last().isEmpty()) rows.removeLast()
        return rows
    }

    private fun merge(keys: Array<TextAttributesKey>, scheme: EditorColorsScheme): TextAttributes? =
        keys.mapNotNull { scheme.getAttributes(it) }.reduceOrNull { below, above -> TextAttributes.merge(below, above) }

    private data class Piece(
        val text: String,
        val x: Double,
        val width: Double,
        val font: Font,
        val attributes: TextAttributes?,
        val isWord: Boolean,
    ) {
        fun part(start: Int, end: Int, x: Double, fonts: FontRenderContext): Piece =
            text.substring(start, end).let { copy(text = it, x = x, width = width(it, font, fonts)) }
    }

    private class Layout(val key: LayoutKey, val rows: List<List<Piece>>, val width: Int)

    /** Everything the measurements depend on. */
    private data class LayoutKey(val wrapWidth: Int?, val font: Font, val tabSize: Int) {
        companion object {
            fun of(editor: Editor): LayoutKey {
                val visible = editor.scrollingModel.visibleArea.width
                return LayoutKey(
                    visible.takeIf { editor.settings.isUseSoftWraps && it > 0 },
                    editor.colorsScheme.getFont(EditorFontType.PLAIN),
                    editor.settings.getTabSize(editor.project),
                )
            }
        }
    }

    companion object {
        /** What the layout depends on in [editor] now, to ask many renderers whether they are outdated. */
        fun measures(editor: Editor): Any = LayoutKey.of(editor)

        private fun font(text: String, attributes: TextAttributes?, scheme: EditorColorsScheme): Font =
            UIUtil.getFontWithFallbackIfNeeded(scheme.getFont(EditorFontType.forJavaStyle(attributes?.fontType ?: Font.PLAIN)), text)

        private fun width(text: String, font: Font, fonts: FontRenderContext): Double = font.getStringBounds(text, fonts).width
    }
}
