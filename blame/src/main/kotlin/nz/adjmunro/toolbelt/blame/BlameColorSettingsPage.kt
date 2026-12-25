package nz.adjmunro.toolbelt.blame

import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.fileTypes.PlainSyntaxHighlighter
import com.intellij.openapi.fileTypes.SyntaxHighlighter
import com.intellij.openapi.options.colors.AttributesDescriptor
import com.intellij.openapi.options.colors.ColorDescriptor
import com.intellij.openapi.options.colors.ColorSettingsPage
import javax.swing.Icon

/** Settings, Editor, Color Scheme, Git Blame. */
class BlameColorSettingsPage : ColorSettingsPage {
    override fun getDisplayName(): String = "Git Blame"

    override fun getIcon(): Icon? = null

    override fun getHighlighter(): SyntaxHighlighter = PlainSyntaxHighlighter()

    override fun getAttributeDescriptors(): Array<AttributesDescriptor> =
        arrayOf(AttributesDescriptor("Blame text", BlameInlayRenderer.BLAME_TEXT))

    override fun getColorDescriptors(): Array<ColorDescriptor> = ColorDescriptor.EMPTY_ARRAY

    override fun getAdditionalHighlightingTagToDescriptorMap(): Map<String, TextAttributesKey> =
        mapOf("blame" to BlameInlayRenderer.BLAME_TEXT)

    override fun getDemoText(): String = """
        fun total(items: List<Item>): Int {
            return items.sumOf { it.price }    <blame>Ada Lovelace, 3 weeks ago · Add up prices in one pass</blame>
        }
    """.trimIndent()
}
