package nz.adjmunro.toolbelt.mismatch

import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.fileTypes.PlainSyntaxHighlighter
import com.intellij.openapi.fileTypes.SyntaxHighlighter
import com.intellij.openapi.options.colors.AttributesDescriptor
import com.intellij.openapi.options.colors.ColorDescriptor
import com.intellij.openapi.options.colors.ColorSettingsPage
import javax.swing.Icon

/** Settings, Editor, Color Scheme, Type Mismatch Hints. */
class MismatchColorSettingsPage : ColorSettingsPage {
    override fun getDisplayName(): String = "Type Mismatch Hints"

    override fun getIcon(): Icon? = null

    override fun getHighlighter(): SyntaxHighlighter = PlainSyntaxHighlighter()

    override fun getAttributeDescriptors(): Array<AttributesDescriptor> = arrayOf(
        AttributesDescriptor("Type the code needs", MismatchColors.EXPECTED),
        AttributesDescriptor("Type the code got", MismatchColors.ACTUAL),
        AttributesDescriptor("Everything else in the hint", MismatchColors.CONTEXT),
    )

    override fun getColorDescriptors(): Array<ColorDescriptor> = ColorDescriptor.EMPTY_ARRAY

    override fun getAdditionalHighlightingTagToDescriptorMap(): Map<String, TextAttributesKey> =
        mapOf("c" to MismatchColors.CONTEXT, "e" to MismatchColors.EXPECTED, "a" to MismatchColors.ACTUAL)

    override fun getDemoText(): String = """
        val port: Int = "8080"   <c>needs </c><e>Int</e><c>, got </c><a>String</a>
        val ids: Map<String, List<Long>> = load()   <c>Map<…, List<needs </c><e>Long</e><c> got </c><a>Int</a><c>>></c>
        greet(user.name)   <c>needs </c><e>non-null</e><c> String</c>
    """.trimIndent()
}
