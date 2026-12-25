package nz.adjmunro.toolbelt.palette

import com.intellij.configurationStore.deserialize
import com.intellij.configurationStore.serialize
import com.intellij.openapi.wm.ToolWindowType
import com.intellij.testFramework.fixtures.BasePlatformTestCase

class PaletteStateTest : BasePlatformTestCase() {
    fun `test everything survives being saved`() {
        val root = split(split(Node("Project"), Node("Expect/Actual", visible = false), down = true, share = 0.3f), Node("Build & Run"), share = 0.7f)
        val palettes = listOf(
            Palette(3, open = true, selected = 1, used = 9, tabs = listOf(PaletteTab(4), PaletteTab(7, "My tab", root)), bounds = Bounds(-5, 6, 700, 800)),
            Palette(5, open = false, tabs = listOf(PaletteTab(8, root = Node("Gradle")))),
        )
        val home = Home("Project", "dock-window-2", Side.BOTTOM, true, 4, 0.2f, 0.7f, ToolWindowType.FLOATING, ToolWindowType.SLIDING, autoHide = true, button = false)
        val state = PaletteState(palettes, listOf(home, Home("Gradle")))
        assertEquals(state, serialize(state)!!.deserialize(PaletteState::class.java))

        val last = LastPalettes.Data(palettes)
        assertEquals(last, serialize(last)!!.deserialize(LastPalettes.Data::class.java))
    }

    fun `test a file that makes no sense is repaired`() {
        val tab = PaletteTab(1, root = tree("a"))
        val broken = PaletteState(
            listOf(
                Palette(1, selected = 9, tabs = listOf(tab, tab, PaletteTab(2, root = tree("(b | b)")))),
                Palette(1, tabs = listOf(PaletteTab(3, root = tree("c")))),
                Palette(2, tabs = emptyList()),
            ),
        )
        assertEquals("[a, *b]", broken.repaired().text())
    }
}
