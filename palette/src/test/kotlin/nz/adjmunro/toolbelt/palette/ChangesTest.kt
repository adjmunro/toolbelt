package nz.adjmunro.toolbelt.palette

import com.intellij.openapi.wm.ToolWindowType
import junit.framework.TestCase
import java.awt.Rectangle

/** What every drop does to the palettes. */
class ChangesTest : TestCase() {
    private val bounds = Bounds(1, 2, 300, 400)

    // Tool windows

    fun `test a tool window dropped on an edge`() {
        val state = palettes(listOf("(a | b)"), listOf("(c / d)"))
        assertEquals("[*(a | (b / c))] [*d]", state.drop(Cargo.ToolWindow("c", from = 2), Target.Edge(1, Side.BOTTOM, "b")).text())
        assertEquals("from the main window", "[*((x | a) | b)] [*(c / d)]", state.drop(Cargo.ToolWindow("x"), Target.Edge(1, Side.LEFT, "a")).text())
        assertEquals("within its own tab", "[*(b / a)] [*(c / d)]", state.drop(Cargo.ToolWindow("a", from = 1), Target.Edge(1, Side.BOTTOM, "b")).text())
        assertEquals("on itself", state, state.drop(Cargo.ToolWindow("a", from = 1), Target.Edge(1, Side.BOTTOM, "a")))
        assertEquals("next to nothing else", palettes(listOf("a")), palettes(listOf("a")).drop(Cargo.ToolWindow("a", 1), Target.Edge(1, Side.LEFT)))
    }

    fun `test the last tool window that leaves closes its tab and its palette`() {
        assertEquals("[*(a | c)]", palettes(listOf("a"), listOf("c")).drop(Cargo.ToolWindow("c", 2), Target.Edge(1, Side.RIGHT, "a")).text())
        assertEquals("[*(a | c)] [*d]", palettes(listOf("a"), listOf("*c", "d")).drop(Cargo.ToolWindow("c", 2), Target.Edge(1, Side.RIGHT, "a")).text())
    }

    fun `test a tool window that is there already moves instead of appearing twice`() {
        val state = palettes(listOf("(a | b)"), listOf("(a / c)"))
        assertEquals("[*(b | a)] [*c]", state.drop(Cargo.ToolWindow("a", 2), Target.Edge(1, Side.RIGHT, "b")).text())
        assertEquals("next to itself nothing changes", state, state.drop(Cargo.ToolWindow("a", 2), Target.Edge(1, Side.RIGHT, "a")))
    }

    fun `test a tool window dropped as a tab`() {
        val state = palettes(listOf("(a | b)", "*c"))
        assertEquals("[*a, b, c]", state.drop(Cargo.ToolWindow("a", 1), Target.Strip(1, 0)).text())
        assertEquals("[b, c, *a]", state.drop(Cargo.ToolWindow("a", 1), Target.Strip(1, 2)).text())
        assertEquals("the only one in its tab moves the tab", "[*c, (a | b)]", state.drop(Cargo.ToolWindow("c", 2), Target.Strip(1, 0)).text())
        assertEquals("an empty tab was waiting for it", "[*x]", palettes(listOf("-")).drop(Cargo.ToolWindow("x"), Target.Strip(1, 1)).text())
    }

    fun `test a tool window dropped over nothing`() {
        val state = palettes(listOf("(a | b)")).drop(Cargo.ToolWindow("a", 1), Target.NewPalette(bounds))
        assertEquals("[*b] [*a]", state.text())
        assertEquals(bounds, state.palettes[1].bounds)
        val alone = palettes(listOf("a"))
        assertEquals("one that is alone only moves its window", alone, alone.drop(Cargo.ToolWindow("a", 1), Target.NewPalette(bounds)))
    }

    fun `test a tool window dropped on the main window leaves every tab`() {
        assertEquals("[*b] [*c]", palettes(listOf("(a | b)", "a"), listOf("(c | a)")).drop(Cargo.ToolWindow("a", 1), Target.Main()).text())
        val closed = palettes(listOf("a"), listOf("(a | b)")).withClosed(1)
        assertEquals("a closed palette keeps it", "closed [*a] [*b]", closed.drop(Cargo.ToolWindow("a", 2), Target.Main()).text())
    }

    // Tabs

    fun `test a tab dropped on an edge brings its arrangement`() {
        val state = palettes(listOf("a", "*(b / c)"), listOf("(d | e)"))
        assertEquals("[*a] [*(d | ((b / c) / e))]", state.drop(Cargo.Tab(2), Target.Edge(3, Side.TOP, "e")).text())
        assertEquals("on itself", state, state.drop(Cargo.Tab(2), Target.Edge(2, Side.TOP, "b")))
        assertEquals("[*(d | (e | a))]", palettes(listOf("a"), listOf("(d | e)")).drop(Cargo.Tab(1), Target.Edge(2, Side.RIGHT, "e")).text())
    }

    fun `test a tab that shares tool windows with where it lands`() {
        val state = palettes(listOf("(a | b)"), listOf("(b | c)"))
        assertEquals("the ones that arrive count", "[*((a | b) | c)]", state.drop(Cargo.Tab(1), Target.Edge(2, Side.LEFT, "c")).text())
        assertEquals("but not the one it lands next to", "[*((a | b) | c)]", state.drop(Cargo.Tab(1), Target.Edge(2, Side.LEFT, "b")).text())
    }

    fun `test tabs move within a strip and between strips`() {
        val state = palettes(listOf("a", "*b", "c"), listOf("d"))
        fun moved(tab: Int, palette: Int, index: Int) = state.drop(Cargo.Tab(tab), Target.Strip(palette, index)).text()
        assertEquals("[*b, a, c] [*d]", moved(2, 1, 0))
        assertEquals("[a, c, *b] [*d]", moved(2, 1, 3))
        assertEquals("[b, *a, c] [*d]", moved(1, 1, 2))
        assertEquals("where it is", "[a, *b, c] [*d]", moved(2, 1, 1))
        assertEquals("where it is, from the other side", "[a, *b, c] [*d]", moved(2, 1, 2))
        assertEquals("[a, *c] [*b, d]", moved(2, 2, 0))
        assertEquals("its palette was all it had", "[a, *d, b, c]", moved(4, 1, 1))
        assertEquals("the only tab of a palette", "[*d]", palettes(listOf("d")).drop(Cargo.Tab(1), Target.Strip(1, 0)).text())
    }

    fun `test a tab dropped over nothing or on the main window`() {
        val state = palettes(listOf("a", "*(b | c)"), listOf("c"))
        val out = state.withName(2, "Build").drop(Cargo.Tab(2), Target.NewPalette(bounds))
        assertEquals("[*a] [*c] [*(b | c)]", out.text())
        assertEquals("it keeps its name", "Build", out.palettes[2].front!!.name)
        assertEquals("[*a]", state.drop(Cargo.Tab(2), Target.Main()).text())
    }

    // Palettes

    fun `test two palettes joined at an edge keep all their tabs`() {
        val state = palettes(listOf("a", "*b"), listOf("c", "*(d / e)", "f"))
        val joined = state.drop(Cargo.Whole(2), Target.Edge(2, Side.RIGHT, share = 0.25f))
        assertEquals("[a, *(b | (d / e)), c, f]", joined.text())
        assertEquals(0.75f, joined.tab(2)!!.root!!.share, 0.001f)
        assertEquals("on itself", state, state.drop(Cargo.Whole(2), Target.Edge(4, Side.RIGHT)))
    }

    fun `test a palette dropped as tabs`() {
        val state = palettes(listOf("a", "*b"), listOf("c", "*d"))
        assertEquals("[a, c, *d, b]", state.drop(Cargo.Whole(2), Target.Strip(1, 1)).text())
        assertEquals("on itself", state, state.drop(Cargo.Whole(1), Target.Strip(1, 0)))
        assertEquals("[*d]", palettes(listOf("-"), listOf("d")).drop(Cargo.Whole(2), Target.Strip(1, 1)).text())
    }

    fun `test nothing that can be dropped anywhere loses a tool window`() {
        val state = palettes(listOf("(a | (b / ~c))", "*d", "-"), listOf("*(e | a)", "f"), listOf("g"))
        val all = state.everything()
        val cargo = state.palettes.map { Cargo.Whole(it.id) } + state.palettes.flatMap { it.tabs }.flatMap { tab ->
            listOf(Cargo.Tab(tab.id)) + tab.root.cells.map { Cargo.ToolWindow(it.id, tab.id) }
        }
        val targets = state.palettes.flatMap { palette -> (0..palette.tabs.size).map { Target.Strip(palette.id, it) } } + Target.NewPalette(bounds) +
            state.palettes.flatMap { it.tabs }.flatMap { tab ->
                Side.entries.flatMap { side -> (tab.root.cells.map { it.id } + null).map { Target.Edge(tab.id, side, it) } }
            }
        var drops = 0
        for (what in cargo) for (where in targets) {
            val after = state.drop(what, where)
            assertEquals("$what to $where: ${after.text()}", all, after.everything())
            assertEquals("$what to $where: something isn't right: ${after.text()}", after, after.repaired())
            drops++
        }
        assertTrue("$drops", drops > 500)
    }

    private fun PaletteState.everything() = palettes.flatMap { it.tabs }.flatMap { it.root.cells }.map { it.id }.toSortedSet()

    fun `test docking at an edge gives a tool window a new home`() {
        val home = Home("a", "dock-window-1", Side.LEFT, true, 3, 0.4f, 0.6f, ToolWindowType.WINDOWED, ToolWindowType.DOCKED, button = false)
        assertEquals(home.copy(pane = "root", side = Side.BOTTOM, split = false, order = -1, type = ToolWindowType.DOCKED), home.dockedAt(Side.BOTTOM, false))
    }

    // The rest

    fun `test the selected tab stays selected when another one closes`() {
        val state = palettes(listOf("a", "*b", "c"))
        assertEquals("[*b, c]", state.withoutTab(1).text())
        assertEquals("[a, *c]", state.withoutTab(2).text())
        assertEquals("[a, *b]", state.withoutTab(3).text())
        assertEquals("[a, *b]", palettes(listOf("a", "b", "*c")).withoutTab(3).text())
        assertEquals("", palettes(listOf("a")).withoutTab(1).text())
    }

    fun `test the palette used last gets new tool windows`() {
        val state = palettes(listOf("a"), listOf("b"))
        assertEquals("[*a] [*(b | x)]", state.withToolWindow("x").text())
        assertEquals("[*(a | x)] [*b]", state.withFront(1).withToolWindow("x").text())
        assertEquals("[*x]", PaletteState().withToolWindow("x").text())
        assertEquals("one that is there already isn't added twice", "[*a] [*b]", state.withToolWindow("b").text())
    }

    fun `test closed palettes are kept, but not for ever and not empty ones`() {
        assertEquals("closed [*a] [*b]", palettes(listOf("a"), listOf("b")).withClosed(1).text())
        assertEquals("[*b]", palettes(listOf("-"), listOf("b")).withClosed(1).text())
        val many = (1..15).fold(PaletteState()) { state, i -> state.withNewPalette(tab = PaletteTab(i, root = Node("w$i"))).let { it.withClosed(it.palettes.last().id) } }
        assertEquals((6..15).map { "w$it" }, many.palettes.map { it.front!!.root!!.id })
    }

    fun `test a window that the IDE floats becomes a palette where it is`() {
        val state = palettes(listOf("a")).withPaletteFor("x", Rectangle(5, 6, 7, 8))
        assertEquals("[*a] [*x]", state.text())
        assertEquals(Bounds(5, 6, 7, 8), state.recent.first().bounds)
        assertEquals("tabs have IDs of their own", 2, state.palettes.flatMap { it.tabs }.map { it.id }.toSet().size)
    }
}
