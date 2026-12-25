package dev.toolbelt.panel

import com.intellij.configurationStore.deserialize
import com.intellij.configurationStore.serialize
import com.intellij.openapi.wm.ToolWindowType
import com.intellij.testFramework.fixtures.BasePlatformTestCase

class PanelStateTest : BasePlatformTestCase() {
    fun `test everything survives being saved`() {
        val seats = listOf(Seat("Project", Side.RIGHT, true, 3, false), Seat("Expect/Actual"))
        val tabs = listOf(PanelTab("Build & run", seats, Shares(0.1f, 0.2f, 0.3f, 0.4f, 0.5f, 0.6f, 0.7f, 0.8f)), PanelTab("Empty"))
        val home = Home(
            "Project", "dock-window-2", Side.BOTTOM, true, 4, 0.2f, 0.7f, ToolWindowType.FLOATING, ToolWindowType.SLIDING, autoHide = true, button = false,
        )
        val state = PanelState(open = true, selected = 1, tabs = tabs, homes = listOf(home, Home("Gradle")))
        assertEquals(state, serialize(state)!!.deserialize(PanelState::class.java))

        val last = LastPanel.Data(1, tabs, LastPanel.Bounds(-5, 6, 700, 800))
        assertEquals(last, serialize(last)!!.deserialize(LastPanel.Data::class.java))
    }

    fun `test tool windows fill the panel one spot at a time`() {
        val ids = listOf("a", "b", "c", "d", "e", "f")
        val full = ids.fold(PanelState().withNewTab()) { state, id -> state.withSeat(id) }

        val seats = full.current!!.seats
        assertEquals(ids, seats.filter { it.visible }.map { it.id })
        assertEquals("each has a spot of its own", 6, seats.map { it.spot }.toSet().size)

        val more = full.withSeat("g").current!!
        assertEquals("the first one makes room but stays in the tab", listOf("a"), more.seats.filter { !it.visible }.map { it.id })
        assertEquals(more.seat("a")!!.spot, more.seat("g")!!.spot)

        val again = full.withSeat("b")
        assertEquals("one that is there already isn't added twice", 6, again.current!!.seats.size)
    }

    fun `test the selected tab stays selected when tabs move or close`() {
        val four = (1..4).fold(PanelState()) { state, _ -> state.withNewTab() }.copy(selected = 1)
        fun PanelState.now() = tabs.joinToString("") { it.name.removePrefix("Tab ") } to current?.name

        assertEquals("2134" to "Tab 2", four.withTabMoved(1, 0).now())
        assertEquals("1342" to "Tab 2", four.withTabMoved(1, 3).now())
        assertEquals("2341" to "Tab 2", four.withTabMoved(0, 3).now())
        assertEquals("1234" to "Tab 2", four.withTabMoved(0, 9).now())
        assertEquals("234" to "Tab 2", four.withoutTab(0).now())
        assertEquals("134" to "Tab 3", four.withoutTab(1).now())
        assertEquals("123" to "Tab 3", four.copy(selected = 3).withoutTab(3).now())
        assertEquals("a name that is free again is used again", "1342" to "Tab 2", four.withoutTab(1).withNewTab().now())
    }
}
