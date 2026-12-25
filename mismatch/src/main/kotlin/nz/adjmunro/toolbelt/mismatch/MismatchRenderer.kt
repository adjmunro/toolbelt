package nz.adjmunro.toolbelt.mismatch

import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorCustomElementRenderer
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.colors.EditorColorsScheme
import com.intellij.openapi.editor.colors.EditorFontType
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.util.ui.GraphicsUtil
import com.intellij.util.ui.UIUtil
import java.awt.Font
import java.awt.Graphics2D
import java.awt.geom.Rectangle2D
import kotlin.math.ceil

/** Paints a hint in the editor's own font, a few spaces after the code. */
class MismatchRenderer(var hint: LineHint) : EditorCustomElementRenderer {
    val text: String get() = hint.segments.plainText

    fun update(inlay: Inlay<*>, new: LineHint) {
        val samePaint = hint.segments == new.segments
        hint = new
        if (samePaint) return
        inlay.update()
        // update() repaints only when the width changed.
        inlay.repaint()
    }

    override fun calcWidthInPixels(inlay: Inlay<*>): Int {
        val editor = inlay.editor
        return gap(editor) + hint.segments.sumOf { width(editor, it) }.coerceAtLeast(1)
    }

    override fun paint(inlay: Inlay<*>, g: Graphics2D, targetRegion: Rectangle2D, textAttributes: TextAttributes) {
        val editor = inlay.editor
        GraphicsUtil.setupAntialiasing(g)
        var x = targetRegion.x + gap(editor)
        for (segment in hint.segments) {
            val attributes = attributes(editor.colorsScheme, segment.role)
            val width = width(editor, segment)
            attributes.backgroundColor?.let {
                g.color = it
                g.fill(Rectangle2D.Double(x, targetRegion.y, width.toDouble(), targetRegion.height))
            }
            g.color = attributes.foregroundColor ?: editor.colorsScheme.defaultForeground
            g.font = font(editor, segment)
            g.drawString(segment.text, x.toFloat(), targetRegion.y.toFloat() + editor.ascent)
            x += width
        }
    }

    private fun width(editor: Editor, segment: Segment): Int =
        editor.contentComponent.getFontMetrics(font(editor, segment)).stringWidth(segment.text)

    private fun font(editor: Editor, segment: Segment): Font {
        val style = attributes(editor.colorsScheme, segment.role).fontType
        // Kotlin names can hold characters the editor font lacks.
        return UIUtil.getFontWithFallbackIfNeeded(editor.colorsScheme.getFont(EditorFontType.forJavaStyle(style)), segment.text)
    }

    private fun attributes(scheme: EditorColorsScheme, role: Segment.Role): TextAttributes =
        scheme.getAttributes(MismatchColors.key(role)) ?: TextAttributes()

    private fun gap(editor: Editor): Int =
        ceil(3.0 * editor.contentComponent.getFontMetrics(editor.colorsScheme.getFont(EditorFontType.PLAIN)).charWidth(' ')).toInt()
}

object MismatchColors {
    /** Defaults are in colorSchemes/ToolbeltMismatchLight.xml and ToolbeltMismatchDark.xml. */
    val CONTEXT: TextAttributesKey = TextAttributesKey.createTextAttributesKey("TOOLBELT_MISMATCH_CONTEXT")
    val EXPECTED: TextAttributesKey = TextAttributesKey.createTextAttributesKey("TOOLBELT_MISMATCH_EXPECTED")
    val ACTUAL: TextAttributesKey = TextAttributesKey.createTextAttributesKey("TOOLBELT_MISMATCH_ACTUAL")

    fun key(role: Segment.Role): TextAttributesKey = when (role) {
        Segment.Role.CONTEXT -> CONTEXT
        Segment.Role.EXPECTED -> EXPECTED
        Segment.Role.ACTUAL -> ACTUAL
    }
}
