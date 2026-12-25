package nz.adjmunro.toolbelt.palette

import com.intellij.openapi.ui.TestDialogManager
import com.intellij.openapi.ui.TestInputDialog
import com.intellij.ui.InplaceButton
import com.intellij.util.ui.UIUtil
import java.awt.Component
import java.awt.event.MouseEvent
import javax.accessibility.AccessibleState

/** Everything in the strip but dragging, which is in [DraggingTest]. */
class TabStripTest : PaletteTestCase() {
    private val strip get() = (windows.last().content as PaletteView).strip
    private val names get() = strip.tabs.map { it.name }

    override fun setUp() {
        super.setUp()
        start(listOf("Project", "*(Terminal | ~Gradle)", "-"))
        windows.last().layout()
    }

    fun `test a tab goes by the tool windows it shows until it gets a name`() {
        assertEquals(listOf("Project", "Terminal", "New Tab"), names)
        manager.getToolWindow("Gradle")!!.show()
        flush()
        assertEquals(listOf("Project", "Terminal, Gradle", "New Tab"), names)
        // The IDE's action for a tool window outlives the test, and only a new name is news to it.
        val name = "Gradle ${System.nanoTime()}"
        manager.getToolWindow("Gradle")!!.stripeTitle = name
        assertEquals(listOf("Project", "Terminal, $name", "New Tab"), names)
    }

    fun `test a click selects`() {
        click(strip.tabs[0])
        assertEquals("[*Project, (Terminal | Gradle), -]", shown.replace("~", ""))
        assertEquals(listOf(true, false, false), strip.tabs.map { it.isSelected })
        assertEquals("for a screen reader", listOf(true, false, false), strip.tabs.map { AccessibleState.SELECTED in it.accessibleContext.accessibleStateSet.toArray() })
    }

    fun `test the buttons add and close tabs`() {
        press(UIUtil.findComponentsOfType(strip, InplaceButton::class.java).first { it.parent === strip })
        assertEquals("[Project, (Terminal | ~Gradle), -, *-]", shown)

        press(UIUtil.findComponentOfType(strip.tabs[1], InplaceButton::class.java)!!)
        assertEquals("[Project, -, *-]", shown)
        assertEquals("main BOTTOM hidden", where("Terminal"))

        click(strip.tabs[0], button = MouseEvent.BUTTON2)
        assertEquals("[-, *-]", shown)
    }

    fun `test a double click renames, and an empty name goes back to the tool windows`() {
        var answer: String? = " Run and debug "
        val old = TestDialogManager.setTestInputDialog(TestInputDialog { answer })
        try {
            click(strip.tabs[1], count = 2)
            assertEquals(listOf("Project", "Run and debug", "New Tab"), names)
            answer = null
            click(strip.tabs[1], count = 2)
            assertEquals("Esc", "Run and debug", names[1])
            answer = ""
            click(strip.tabs[1], count = 2)
            assertEquals("Terminal", names[1])
        } finally {
            TestDialogManager.setTestInputDialog(old)
        }
    }

    fun `test every tab can be reached however many there are`() {
        repeat(30) { palettes.addTab(1) }
        windows.last().layout()
        assertEquals(33, strip.tabs.size)
        assertTrue(strip.tabs.all { it.width >= 10 && it.height > 10 })
        val single = strip.tabs.map { it.bounds }
        assertTrue("they don't overlap", single.zipWithNext().all { (a, b) -> a.x + a.width <= b.x })
    }

    private fun click(on: Component, button: Int = MouseEvent.BUTTON1, count: Int = 1) {
        for (id in listOf(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED, MouseEvent.MOUSE_CLICKED)) send(on, id, button, count)
    }

    private fun press(button: InplaceButton) {
        button.setSize(16, 16)
        for (id in listOf(MouseEvent.MOUSE_ENTERED, MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED)) send(button, id, MouseEvent.BUTTON1, 1)
    }

    private fun send(to: Component, id: Int, button: Int, count: Int) =
        to.dispatchEvent(MouseEvent(to, id, System.currentTimeMillis(), 0, 3, 3, count, false, button))
}
