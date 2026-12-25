package dev.toolbelt.palette

import com.intellij.ide.IdeEventQueue
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.ToolWindowType
import com.intellij.openapi.wm.impl.ToolWindowImpl
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.util.ui.UIUtil
import java.awt.AWTEvent
import java.awt.Component
import java.awt.Point
import java.awt.Rectangle
import java.awt.Window
import java.awt.event.ComponentEvent
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import javax.swing.JComponent
import javax.swing.JFrame
import javax.swing.SwingUtilities

/** Mouse events go through the IDE's event queue, as real ones do. */
class DraggingTest : PaletteTestCase() {
    fun `test a palette dragged onto the edge of a tool window joins it there`() {
        two()
        drag(windows[1], strip(1), Point(1010, 300))
        assertEquals("[*((Terminal | Project) | Gradle)]", shown)
        assertFalse(windows[1].isOpen)
        assertWhere("Terminal" to "palette", "Project" to "palette", "Gradle" to "palette")
    }

    fun `test a palette dropped in the middle or on the strip becomes a tab`() {
        two()
        drag(windows[1], strip(1), Point(1150, 300))
        assertEquals("[(Project | Gradle), *Terminal]", shown)

        two()
        drag(windows[1], strip(1), Point(1003, 110))
        assertEquals("[*Terminal, (Project | Gradle)]", shown)
    }

    fun `test palettes put side by side become one as large as both`() {
        two()
        // Its left edge comes to rest 5 pixels from the right one of the other.
        val from = strip(1)
        drag(windows[1], from, Point(from.x + 1605 - 2000, from.y + 100 - 600))
        assertEquals("[*((Project | Gradle) | Terminal)]", shown)
        assertEquals(Rectangle(1000, 100, 1000, 436), windows[0].frame.bounds)
        assertEquals(0.6f, palettes.state.tab(1)!!.root!!.share, 0.001f)
    }

    fun `test a palette that is let go over nothing only moves`() {
        two()
        drag(windows[1], strip(1), strip(1).apply { translate(100, 150) })
        assertEquals("[*(Project | Gradle)] [*Terminal]", shown)
        assertEquals(Point(2100, 750), windows[1].frame.location)
    }

    fun `test shift keeps a palette from joining`() {
        two()
        drag(windows[1], strip(1), Point(1150, 300), shift = true)
        assertEquals("[*(Project | Gradle)] [*Terminal]", shown)
        assertTrue("it moved all the same", windows[1].frame.x < 1200)
    }

    fun `test Esc puts a palette back and changes nothing`() {
        two()
        press(windows[1], strip(1))
        move(windows[1], Point(1150, 300))
        assertNotNull(preview(windows[0]))
        assertTrue("nobody else should act on it", escape())
        assertNull(preview(windows[0]))
        assertEquals(Point(2000, 600), windows[1].frame.location)

        release(windows[1], Point(1150, 300))
        assertEquals("[*(Project | Gradle)] [*Terminal]", shown)
        assertFalse("without a drag it is an ordinary key", escape())
    }

    fun `test the preview fills the place where it will land`() {
        two()
        press(windows[1], strip(1))
        move(windows[1], Point(1590, 300))
        val cell = cellShowing("Gradle")!!.boundsOnScreen()
        assertEquals(Rectangle(cell.x + cell.width - cell.width / 2, cell.y, cell.width / 2, cell.height), preview(windows[0]))

        move(windows[1], Point(1900, 700))
        assertNull(preview(windows[0]))
        release(windows[1], Point(1900, 700))
    }

    fun `test a tool window dragged out by its header becomes a palette`() {
        start(listOf("(Project | Gradle)"))
        val size = cellShowing("Gradle")!!.width
        drag(windows[0], header("Gradle"), Point(2000, 900))
        assertEquals("[*Project] [*Gradle]", shown)
        assertEquals("under the mouse", Point(1982, 882), windows[1].frame.location)
        assertEquals(maxOf(size, 320), windows[1].frame.width)
        assertEquals("palette", where("Gradle"))
    }

    fun `test a tool window dragged to another palette, or within its own`() {
        two()
        drag(windows[0], header("Project"), Point(2200, 1030))
        assertEquals("[*Gradle] [*(Terminal / Project)]", shown)

        start(listOf("(Project | Gradle)"))
        windows.last().layout()
        drag(windows.last(), header("Project"), Point(1450, 530))
        assertEquals("[*(Gradle / Project)]", shown)
    }

    fun `test letting go where it came from changes nothing`() {
        start(listOf("(Project | Gradle)"))
        val header = header("Project")
        drag(windows[0], header, Point(header.x + 100, header.y + 60))
        assertEquals("[*(Project | Gradle)]", shown)
        drag(windows[0], header, Point(header.x + 3, header.y))
        assertEquals("a click isn't a drag", "[*(Project | Gradle)]", shown)
    }

    fun `test the only tool window of a palette takes its window along`() {
        start(listOf("Project"), listOf("(Gradle | Project)"))
        windows[1].frame.setBounds(2000, 600, 400, 436)
        palettes.bringHere(1, "Project")
        drag(windows[0], header("Project"), Point(500, 900))
        assertEquals("[*Project] [*(Gradle | Project)]", shown)
        assertEquals(Point(482, 882), windows[0].frame.location)
        assertEquals(Point(2000, 600), windows[1].frame.location)
    }

    fun `test a palette in the Dock can't be dropped on`() {
        two()
        windows[0].minimized = true
        drag(windows[1], strip(1), Point(1150, 300))
        assertEquals("[*(Project | Gradle)] [*Terminal]", shown)
    }

    fun `test Esc and shift with a tool window`() {
        two()
        press(windows[0], header("Project"))
        move(windows[0], Point(2010, 800))
        escape()
        release(windows[0], Point(2010, 800))
        assertEquals("[*(Project | Gradle)] [*Terminal]", shown)

        drag(windows[0], header("Project"), Point(2010, 800), shift = true)
        assertEquals("a palette of its own, although there was one below", "[*Gradle] [*Terminal] [*Project]", shown)
    }

    fun `test a tab dragged along the strip moves, and out of it becomes a palette`() {
        start(listOf("*Project", "Gradle", "Terminal"))
        drag(windows[0], tab(0), Point(1560, 110))
        assertEquals("[Gradle, Terminal, *Project]", shown)
        layoutAll()

        drag(windows[0], tab(0), Point(2000, 900))
        assertEquals("[Terminal, *Project] [*Gradle]", shown)
        assertEquals("as large as the one it came from", windows[0].frame.size, windows[1].frame.size)
    }

    fun `test the only tab takes the window along`() {
        start(listOf("Project"))
        drag(windows[0], tab(0), tab(0).apply { translate(300, 200) })
        assertEquals("[*Project]", shown)
        assertEquals(Point(1300, 300), windows[0].frame.location)
        assertEquals(1, windows.size)
    }

    fun `test the buttons in the strip aren't handles`() {
        start(listOf("*Project", "Gradle"))
        val strip = (windows[0].content as PaletteView).strip
        val plus = strip.components.single { it !is TabStrip.Tab } as JComponent
        press(windows[0], center(plus))
        move(windows[0], Point(2000, 900))
        release(windows[0], Point(2000, 900))
        assertEquals("[*Project, Gradle]", shown)
        assertEquals(Point(1000, 100), windows[0].frame.location)
    }

    fun `test a window that the IDE or macOS moves joins when the button is let go`() {
        start(listOf("(Project | Gradle)"))
        val window = floating("Terminal", Rectangle(200, 200, 300, 250))
        layoutAll()
        var pointer = Pointer(Point(210, 210), down = false, shift = false)
        palettes.dragging.systemPointer = { pointer }

        moved(window)
        assertNull("something else moved it", preview(windows[0]))

        pointer = pointer.copy(down = true)
        moved(window)
        pointer = pointer.copy(at = Point(1010, 300))
        waitUntil("no preview") { preview(windows[0]) != null }
        assertEquals("nothing happens yet", "[*(Project | Gradle)]", shown)

        pointer = pointer.copy(down = false)
        waitUntil("it didn't join") { shown == "[*((Terminal | Project) | Gradle)]" }
        assertEquals("palette", where("Terminal"))
        palettes.close(1)
        assertEquals("main BOTTOM hidden", where("Terminal"))
        assertEquals("it lived in a window before", ToolWindowType.WINDOWED, manager.getToolWindow("Terminal")!!.type)
    }

    fun `test resizing a floating window next to a palette doesn't join it`() {
        start(listOf("(Project | Gradle)"))
        val window = floating("Terminal", Rectangle(200, 200, 300, 250))
        var pointer = Pointer(Point(210, 210), down = true, shift = false)
        palettes.dragging.systemPointer = { pointer }
        moved(window)
        window.setSize(400, 250)
        pointer = Pointer(Point(1010, 300), down = true, shift = false)
        Thread.sleep(100)
        flush()
        assertNull(preview(windows[0]))
        pointer = pointer.copy(down = false)
        Thread.sleep(100)
        flush()
        assertEquals("[*(Project | Gradle)]", shown)
    }

    fun `test something can be dropped on a window that the IDE floats`() {
        start(listOf("(Project | Gradle)"))
        floating("Terminal", Rectangle(2000, 600, 300, 250))
        drag(windows[0], header("Project"), Point(2290, 750))
        assertEquals("[*Gradle] [*(Terminal | Project)]", shown)
        assertEquals("where that window was", Rectangle(2000, 600, 300, 250), windows[1].startBounds)
    }

    fun `test nothing is draggable with the feature off`() {
        toggle(false)
        val window = floating("Terminal", Rectangle(200, 200, 300, 250))
        palettes.dragging.systemPointer = { fail("it shouldn't even ask"); null }
        moved(window)
        toggle(true)
        palettes.dragging.systemPointer = { null }
    }

    // Two palettes: one at 1000,100 of 600 by 436, and one at 2000,600 of 400 by 436.

    private fun two() {
        toggle(false)
        PaletteStore.getInstance(project).loadState(PaletteState())
        windows.clear()
        toggle(true)
        start(listOf("(Project | Gradle)"), listOf("Terminal"))
        windows[1].frame.setBounds(2000, 600, 400, 436)
        layoutAll()
    }

    private fun layoutAll() = windows.filter { it.isOpen }.forEach { it.layout() }

    private fun strip(window: Int) = windows[window].frame.location.apply { translate(windows[window].frame.width - 20, 15) }
    private fun tab(index: Int): Point {
        layoutAll()
        return (windows[0].content as PaletteView).strip.tabs[index].boundsOnScreen().let { Point(it.x + 12, it.y + 12) }
    }

    /** Any place on the header that the IDE would let you drag it by. */
    private fun header(id: String): Point {
        layoutAll()
        val decorator = decorator(id)
        val grip = UIUtil.uiTraverser(decorator).filter(JComponent::class.java).first { PlatformInternals.draggableAt(it)?.id == id && it.componentCount == 0 }!!
        val point = center(grip)
        val window = SwingUtilities.getWindowAncestor(grip) as JFrame
        val local = Point(point).also { SwingUtilities.convertPointFromScreen(it, window.rootPane) }
        assertSame("the header of $id can't be reached", grip, SwingUtilities.getDeepestComponentAt(window.rootPane, local.x, local.y))
        return point
    }

    private fun center(component: JComponent) = component.boundsOnScreen().let { Point(it.x + it.width / 2, it.y + it.height / 2) }
    private fun decorator(id: String) = (manager.getToolWindow(id) as ToolWindowImpl).decoratorComponent!!

    /** The IDE opens no such window in tests, so put the tool window into one. */
    private fun floating(id: String, bounds: Rectangle): Window {
        manager.getToolWindow(id)!!.setType(ToolWindowType.WINDOWED, null)
        manager.getToolWindow(id)!!.show()
        flush()
        val frame = object : JFrame() {
            override fun isShowing() = true
            override fun getLocationOnScreen(): Point = location
        }
        frame.bounds = bounds
        frame.rootPane.setBounds(0, 0, bounds.width, bounds.height)
        frame.rootPane.doLayout()
        frame.contentPane.add(decorator(id))
        frame.contentPane.setBounds(0, 0, bounds.width, bounds.height)
        frame.contentPane.doLayout()
        return frame
    }

    private fun moved(window: Window) = IdeEventQueue.getInstance().dispatchEvent(ComponentEvent(window, ComponentEvent.COMPONENT_MOVED))

    private fun waitUntil(message: String, condition: () -> Boolean) = PlatformTestUtil.waitWithEventsDispatching(message, condition, 5)

    private fun preview(window: FakeWindow): Rectangle? = (window.frame.glassPane as JComponent).components.singleOrNull()?.let { (it as JComponent).boundsOnScreen() }

    private fun drag(window: FakeWindow, from: Point, to: Point, shift: Boolean = false) {
        press(window, from, shift)
        move(window, Point((from.x + to.x) / 2, (from.y + to.y) / 2), shift)
        move(window, to, shift)
        release(window, to, shift)
        flush()
        layoutAll()
    }

    private fun press(window: FakeWindow, at: Point, shift: Boolean = false) = send(window, MouseEvent.MOUSE_PRESSED, at, InputEvent.BUTTON1_DOWN_MASK, MouseEvent.BUTTON1, shift)
    private fun move(window: FakeWindow, at: Point, shift: Boolean = false) = send(window, MouseEvent.MOUSE_DRAGGED, at, InputEvent.BUTTON1_DOWN_MASK, 0, shift)
    private fun release(window: FakeWindow, at: Point, shift: Boolean = false) = send(window, MouseEvent.MOUSE_RELEASED, at, 0, MouseEvent.BUTTON1, shift)

    private fun send(window: FakeWindow, id: Int, at: Point, modifiers: Int, button: Int, shift: Boolean) {
        val source: Component = window.frame
        val all = modifiers or if (shift) InputEvent.SHIFT_DOWN_MASK else 0
        IdeEventQueue.getInstance().dispatchEvent(
            MouseEvent(source, id, System.currentTimeMillis(), all, at.x - source.x, at.y - source.y, at.x, at.y, 1, false, button),
        )
    }

    /** Whether it was kept from everyone else. */
    private fun escape(): Boolean {
        var heard = false
        val listener = Disposer.newDisposable(testRootDisposable)
        IdeEventQueue.getInstance().addDispatcher(object : IdeEventQueue.NonLockedEventDispatcher {
            override fun dispatch(e: AWTEvent): Boolean {
                heard = heard || e is KeyEvent
                return true
            }
        }, listener)
        IdeEventQueue.getInstance().dispatchEvent(
            KeyEvent(windows[0].frame, KeyEvent.KEY_PRESSED, System.currentTimeMillis(), 0, KeyEvent.VK_ESCAPE, KeyEvent.CHAR_UNDEFINED),
        )
        Disposer.dispose(listener)
        return !heard
    }
}
