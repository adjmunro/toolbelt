package nz.adjmunro.toolbelt.brackets

import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.options.colors.ColorSettingsPage
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.ui.ColorUtil

class BracketColorsTest : BasePlatformTestCase() {
    fun `test every depth is readable and distinct in light and dark`() {
        for (name in listOf("Default", "Darcula")) {
            val scheme = EditorColorsManager.getInstance().getScheme(name)!!
            val colours = BracketColors.KEYS.map { scheme.getAttributes(it).foregroundColor }
            assertEquals(name, BracketColors.COUNT, colours.toSet().size)
            for (colour in colours) {
                val contrast = ColorUtil.calculateContrastRatio(colour, scheme.defaultBackground)
                assertTrue("$name $colour has contrast $contrast", contrast >= 4.5)
            }
        }
    }

    fun `test the colour page offers and previews every depth`() {
        val page = ColorSettingsPage.EP_NAME.extensionList.filterIsInstance<BracketsColorSettingsPage>().single()
        assertEquals(BracketColors.KEYS.toList(), page.attributeDescriptors.map { it.key })
        for ((tag, _) in page.additionalHighlightingTagToDescriptorMap) assertTrue(tag, "<$tag>" in page.demoText)
    }
}
