package dev.toolbelt.panel

import com.intellij.openapi.ui.TestDialogManager
import com.intellij.openapi.ui.TestInputDialog
import com.intellij.ui.InplaceButton
import com.intellij.util.ui.UIUtil
import java.awt.Component
import java.awt.event.MouseEvent

class TabStripTest : PanelTestCase() {
    private val strip get() = windows.last().strip as TabStrip

    override fun setUp() {
        super.setUp()
        panel.open()
        repeat(2) { panel.addTab() }
        layout()
    }

    fun `test clicking a tab selects it`() {
        click(strip.tabs[0])
        assertEquals(0, panel.state.selected)
        assertEquals(listOf(true, false, false), strip.tabs.map { it.isSelected })
    }

    fun `test the buttons add and close tabs`() {
        press(UIUtil.findComponentsOfType(strip, InplaceButton::class.java).last())
        assertEquals(listOf("Tab 1", "Tab 2", "Tab 3", "Tab 4"), tabNames)
        assertEquals(3, panel.state.selected)

        press(UIUtil.findComponentOfType(strip.tabs[1], InplaceButton::class.java)!!)
        assertEquals(listOf("Tab 1", "Tab 3", "Tab 4"), tabNames)
        assertEquals("Tab 4", panel.state.current!!.name)

        click(strip.tabs[0], button = MouseEvent.BUTTON2)
        assertEquals(listOf("Tab 3", "Tab 4"), strip.tabs.map { it.name })
    }

    fun `test a double click renames`() {
        var answer: String? = " Run and debug "
        val old = TestDialogManager.setTestInputDialog(TestInputDialog { answer })
        try {
            click(strip.tabs[1], count = 2)
            assertEquals(listOf("Tab 1", "Run and debug", "Tab 3"), tabNames)
            assertEquals(tabNames, strip.tabs.map { it.name })

            for (nothing in listOf("  ", null)) {
                answer = nothing
                click(strip.tabs[1], count = 2)
            }
            assertEquals("Run and debug", panel.state.tabs[1].name)
        } finally {
            TestDialogManager.setTestInputDialog(old)
        }
    }

    fun `test dragging a tab moves it`() {
        val tab = strip.tabs[0]
        val past = strip.tabs[2].x + strip.tabs[2].width - 2 - tab.x
        send(tab, MouseEvent.MOUSE_PRESSED)
        send(tab, MouseEvent.MOUSE_DRAGGED, x = tab.width / 2 + 2)
        assertEquals("not before it is over another one", listOf("Tab 1", "Tab 2", "Tab 3"), tabNames)

        send(tab, MouseEvent.MOUSE_DRAGGED, x = past)
        send(tab, MouseEvent.MOUSE_RELEASED, x = past)

        assertEquals(listOf("Tab 2", "Tab 3", "Tab 1"), tabNames)
        assertEquals("Tab 1", panel.state.current!!.name)
        layout()
        send(strip.tabs[0], MouseEvent.MOUSE_DRAGGED, x = past)
        assertEquals("a drag that began elsewhere", listOf("Tab 2", "Tab 3", "Tab 1"), tabNames)
    }

    private fun layout() {
        strip.setSize(800, 40)
        strip.doLayout()
        strip.tabs.forEach { it.doLayout() }
    }

    private fun click(on: Component, button: Int = MouseEvent.BUTTON1, count: Int = 1) {
        for (id in listOf(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED, MouseEvent.MOUSE_CLICKED)) send(on, id, button = button, count = count)
    }

    private fun press(button: InplaceButton) {
        button.setSize(16, 16)
        for (id in listOf(MouseEvent.MOUSE_ENTERED, MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED)) send(button, id)
    }

    private fun send(to: Component, id: Int, x: Int = 3, button: Int = MouseEvent.BUTTON1, count: Int = 1) =
        to.dispatchEvent(MouseEvent(to, id, System.currentTimeMillis(), 0, x, 3, count, false, button))
}
