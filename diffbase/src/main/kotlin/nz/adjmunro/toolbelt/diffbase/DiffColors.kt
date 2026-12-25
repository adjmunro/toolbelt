package nz.adjmunro.toolbelt.diffbase

import com.intellij.openapi.editor.colors.ColorKey
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.EditorColorsScheme
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.fileTypes.PlainSyntaxHighlighter
import com.intellij.openapi.fileTypes.SyntaxHighlighter
import com.intellij.openapi.options.colors.AttributesDescriptor
import com.intellij.openapi.options.colors.ColorDescriptor
import com.intellij.openapi.options.colors.ColorSettingsPage
import com.intellij.ui.JBColor
import java.awt.Color
import javax.swing.Icon

object DiffColors {
    // Defaults are in colorSchemes/ToolbeltDiffBaseLight.xml and ToolbeltDiffBaseDark.xml. The error stripe
    // colour is the mark on the scrollbar.
    val NEW_LINE: TextAttributesKey = key("NEW_LINE")
    val CHANGED_LINE: TextAttributesKey = key("CHANGED_LINE")
    val CHANGED_WORD: TextAttributesKey = key("CHANGED_WORD")
    val OLD_LINE: TextAttributesKey = key("OLD_LINE")
    val OLD_WORD: TextAttributesKey = key("OLD_WORD")

    // The tree follows the IDE theme, not the editor scheme, so these have a colour for each.
    val NEW_FILE: ColorKey = color("NEW_FILE", 0x1A7F37, 0x6CC27A)
    val CHANGED_FILE: ColorKey = color("CHANGED_FILE", 0x3F7D20, 0x9DBF6B)
    val DELETED_FILE: ColorKey = color("DELETED_FILE", 0xC9353F, 0xF0777F)
    val CHANGED_FOLDER: ColorKey = color("CHANGED_FOLDER", 0x55804F, 0x8FB58B)

    fun attributes(scheme: EditorColorsScheme, key: TextAttributesKey): TextAttributes = scheme.getAttributes(key) ?: TextAttributes()

    fun treeColor(key: ColorKey): Color? = EditorColorsManager.getInstance().globalScheme.getColor(key)

    /**
     * [background] on the caret's row. The row is as much lighter or darker than the rest as it is on a
     * plain line, so both the change and the caret's row stay visible.
     */
    fun onCaretRow(background: Color, scheme: EditorColorsScheme, caretRow: Color?): Color {
        if (caretRow == null) return background
        val plain = scheme.defaultBackground
        fun shift(channel: Color.() -> Int) = (background.channel() + caretRow.channel() - plain.channel()).coerceIn(0, 255)
        return Color(shift(Color::getRed), shift(Color::getGreen), shift(Color::getBlue))
    }

    private fun key(name: String) = TextAttributesKey.createTextAttributesKey("TOOLBELT_DIFF_BASE_$name")

    private fun color(name: String, light: Int, dark: Int) =
        ColorKey.createColorKey("TOOLBELT_DIFF_BASE_$name", JBColor(light, dark))
}

/** Settings, Editor, Color Scheme, Toolbelt Diff Base. */
class DiffColorSettingsPage : ColorSettingsPage {
    override fun getDisplayName(): String = "Toolbelt Diff Base"

    override fun getIcon(): Icon? = null

    override fun getHighlighter(): SyntaxHighlighter = PlainSyntaxHighlighter()

    override fun getAttributeDescriptors(): Array<AttributesDescriptor> = arrayOf(
        AttributesDescriptor("Editor//New line", DiffColors.NEW_LINE),
        AttributesDescriptor("Editor//Changed line", DiffColors.CHANGED_LINE),
        AttributesDescriptor("Editor//Changed words", DiffColors.CHANGED_WORD),
        AttributesDescriptor("Editor//Old line", DiffColors.OLD_LINE),
        AttributesDescriptor("Editor//Changed words in an old line", DiffColors.OLD_WORD),
    )

    override fun getColorDescriptors(): Array<ColorDescriptor> = arrayOf(
        ColorDescriptor("Project tree//New file", DiffColors.NEW_FILE, ColorDescriptor.Kind.FOREGROUND),
        ColorDescriptor("Project tree//Changed file", DiffColors.CHANGED_FILE, ColorDescriptor.Kind.FOREGROUND),
        ColorDescriptor("Project tree//Deleted file", DiffColors.DELETED_FILE, ColorDescriptor.Kind.FOREGROUND),
        ColorDescriptor("Project tree//Folder with changes", DiffColors.CHANGED_FOLDER, ColorDescriptor.Kind.FOREGROUND),
    )

    override fun getAdditionalHighlightingTagToDescriptorMap(): Map<String, TextAttributesKey> = mapOf(
        "new" to DiffColors.NEW_LINE,
        "changed" to DiffColors.CHANGED_LINE,
        "word" to DiffColors.CHANGED_WORD,
        "old" to DiffColors.OLD_LINE,
        "oldword" to DiffColors.OLD_WORD,
    )

    override fun getDemoText(): String = """
        class Basket {
        <old>    fun total() = items.sumOf { it.<oldword>price</oldword> }</old>
        <changed>    fun total() = items.sumOf { it.<word>priceWithTax</word> }</changed>

        <new>    fun isEmpty() = items.isEmpty()</new>
        <old>    fun clear() = items.clear()</old>
        }
    """.trimIndent()
}
