package nz.adjmunro.toolbelt.verticalmap.picture

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.ui.ColorUtil
import com.intellij.ui.JBColor
import nz.adjmunro.toolbelt.canvas.MapColors
import nz.adjmunro.toolbelt.verticalmap.Part
import java.awt.Color
import javax.swing.UIManager

/** Whether the text can be read, with the colours that the two themes of the IDE have. */
class InkTest : BasePlatformTestCase() {
    private fun inBothThemes(action: (String) -> Unit) {
        val keys = listOf("ToolWindow.background", "Label.foreground")
        val before = keys.associateWith(UIManager::get)
        val wasDark = !JBColor.isBright()
        try {
            for ((isDark, background, text) in listOf(Triple(true, 0x191A1C, 0xD1D3D9), Triple(false, 0xFFFFFF, 0x000000))) {
                JBColor.setDark(isDark)
                UIManager.put(keys[0], Color(background))
                UIManager.put(keys[1], Color(text))
                assertEquals(Color(background), Color(MapColors.background.rgb))
                action(if (isDark) "dark" else "light")
            }
        } finally {
            JBColor.setDark(wasDark)
            before.forEach(UIManager::put)
        }
    }

    private val surfaces get() = Part.entries.map { it.tint.fill } + MapColors.tint(null).fill

    fun `test everything can be read on every tint`() = inBothThemes { theme ->
        for (surface in surfaces) for (kind in ItemKind.entries) for (isLink in listOf(false, true)) {
            val contrast = ColorUtil.calculateContrastRatio(Ink().of(kind, surface, isFaded = false, isLink), surface)
            assertTrue("$kind on $surface in the $theme theme: $contrast", contrast >= 4.5)
        }
    }

    fun `test what is faded can still be read, and is weaker than the rest`() = inBothThemes { theme ->
        for (surface in surfaces) for (kind in ItemKind.entries) for (on in listOf(MapColors.faded(surface), surface)) {
            val faded = ColorUtil.calculateContrastRatio(Ink().of(kind, on, isFaded = true), on)
            val full = ColorUtil.calculateContrastRatio(Ink().of(kind, on, isFaded = false), on)
            assertTrue("$kind on $on in the $theme theme: $faded", faded >= 3.0)
            assertTrue("$kind on $on in the $theme theme: $faded and $full", faded < full * 0.8)
        }
    }
}
