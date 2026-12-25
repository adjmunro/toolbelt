package nz.adjmunro.toolbelt.brackets

import com.intellij.openapi.editor.colors.EditorColorsScheme
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.fileTypes.PlainSyntaxHighlighter
import com.intellij.openapi.fileTypes.SyntaxHighlighter
import com.intellij.openapi.options.colors.AttributesDescriptor
import com.intellij.openapi.options.colors.ColorDescriptor
import com.intellij.openapi.options.colors.ColorSettingsPage
import java.awt.Color
import javax.swing.Icon

object BracketColors {
    const val COUNT: Int = 7

    /** Defaults are in colorSchemes/ToolbeltBracketsLight.xml and ToolbeltBracketsDark.xml. */
    val KEYS: Array<TextAttributesKey> =
        Array(COUNT) { TextAttributesKey.createTextAttributesKey("TOOLBELT_BRACKET_DEPTH_${it + 1}") }

    fun color(scheme: EditorColorsScheme, depth: Int): Color =
        scheme.getAttributes(KEYS[depth % COUNT])?.foregroundColor ?: scheme.defaultForeground

    fun Color.withOpacity(percent: Int): Color = Color(red, green, blue, 255 * percent / 100)
}

/** Settings, Editor, Color Scheme, Toolbelt Brackets. */
class BracketsColorSettingsPage : ColorSettingsPage {
    override fun getDisplayName(): String = "Toolbelt Brackets"

    override fun getIcon(): Icon? = null

    override fun getHighlighter(): SyntaxHighlighter = PlainSyntaxHighlighter()

    override fun getAttributeDescriptors(): Array<AttributesDescriptor> =
        Array(BracketColors.COUNT) { AttributesDescriptor("Depth ${it + 1}", BracketColors.KEYS[it]) }

    override fun getColorDescriptors(): Array<ColorDescriptor> = ColorDescriptor.EMPTY_ARRAY

    override fun getAdditionalHighlightingTagToDescriptorMap(): Map<String, TextAttributesKey> =
        BracketColors.KEYS.withIndex().associate { (i, key) -> "d${i + 1}" to key }

    override fun getDemoText(): String = """
        class Demo<d1>{</d1>
            fun load<d2>(</d2>ids: List<d3><</d3>Int<d3>></d3><d2>)</d2> <d2>{</d2>
                ids.forEach <d3>{</d3> id ->
                    show<d4>(</d4>rows<d5>[</d5>index<d6>(</d6>id, map<d7>[</d7>id<d7>]</d7><d6>)</d6><d5>]</d5><d4>)</d4>
                <d3>}</d3>
            <d2>}</d2>
        <d1>}</d1>
    """.trimIndent()
}
