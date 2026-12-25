package nz.adjmunro.toolbelt.blame

import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.editor.DefaultLanguageHighlighterColors
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorCustomElementRenderer
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.colors.EditorFontType
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.util.ui.GraphicsUtil
import com.intellij.util.ui.UIUtil
import java.awt.Font
import java.awt.Graphics2D
import java.awt.geom.Rectangle2D
import kotlin.math.ceil

/** Paints the blame text in the editor's own font, a few spaces after the code. */
class BlameInlayRenderer(var text: String, private val hasCommit: () -> Boolean) : EditorCustomElementRenderer {
    override fun calcWidthInPixels(inlay: Inlay<*>): Int =
        gap(inlay.editor) + inlay.editor.contentComponent.getFontMetrics(font(inlay.editor)).stringWidth(text).coerceAtLeast(1)

    override fun paint(inlay: Inlay<*>, g: Graphics2D, targetRegion: Rectangle2D, textAttributes: TextAttributes) {
        val editor = inlay.editor
        val attributes = editor.colorsScheme.getAttributes(BLAME_TEXT)
        attributes?.backgroundColor?.let {
            g.color = it
            g.fill(targetRegion)
        }
        g.color = attributes?.foregroundColor ?: editor.colorsScheme.defaultForeground
        g.font = font(editor)
        GraphicsUtil.setupAntialiasing(g)
        g.drawString(text, targetRegion.x.toFloat() + gap(editor), targetRegion.y.toFloat() + editor.ascent)
    }

    /** With no commit, the editor's usual menu is more use than one full of dead entries. */
    override fun getContextMenuGroup(inlay: Inlay<*>): ActionGroup? =
        if (hasCommit()) ActionManager.getInstance().getAction("nz.adjmunro.toolbelt.blame.InlayMenu") as? ActionGroup else null

    private fun font(editor: Editor): Font {
        val style = editor.colorsScheme.getAttributes(BLAME_TEXT)?.fontType ?: Font.PLAIN
        // Names and messages can hold characters the editor font lacks.
        return UIUtil.getFontWithFallbackIfNeeded(editor.colorsScheme.getFont(EditorFontType.forJavaStyle(style)), text)
    }

    private fun gap(editor: Editor): Int =
        ceil(4.0 * editor.contentComponent.getFontMetrics(editor.colorsScheme.getFont(EditorFontType.PLAIN)).charWidth(' ')).toInt()

    companion object {
        /** Falls back to the scheme's own hint colour, so it suits any light, dark or custom scheme. */
        val BLAME_TEXT: TextAttributesKey = TextAttributesKey.createTextAttributesKey(
            "TOOLBELT_BLAME_TEXT",
            DefaultLanguageHighlighterColors.INLAY_TEXT_WITHOUT_BACKGROUND,
        )
    }
}
