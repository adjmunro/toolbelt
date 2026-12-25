package dev.toolbelt.palette

import com.intellij.ide.IdeEventQueue
import com.intellij.ide.ui.UISettings
import com.intellij.openapi.options.advanced.AdvancedSettingType
import com.intellij.openapi.options.advanced.AdvancedSettings
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.ToolWindowAnchor
import com.intellij.openapi.wm.ToolWindowType
import com.intellij.openapi.wm.impl.ToolWindowImpl
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.util.ui.UIUtil
import java.awt.AWTEvent
import java.awt.Point
import java.awt.Rectangle
import java.awt.Window
import java.awt.event.ComponentEvent
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import java.awt.event.WindowEvent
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

    fun `test Esc puts a palette back, even if the mouse moves on before the button is let go`() {
        two()
        press(windows[1], strip(1))
        move(windows[1], Point(1150, 300))
        assertNotNull(preview(windows[0]))
        assertTrue("nobody else should act on it", kept { escape() })
        assertNull(preview(windows[0]))
        assertEquals(Point(2000, 600), windows[1].frame.location)

        assertTrue("nor on the rest of the drag", kept { move(windows[1], Point(1152, 300)) })
        assertNull(preview(windows[0]))
        release(windows[1], Point(1152, 300))
        flush()
        assertEquals("[*(Project | Gradle)] [*Terminal]", shown)
        assertEquals(Point(2000, 600), windows[1].frame.location)
        assertFalse("without a drag it is an ordinary key", kept { escape() })
    }

    fun `test Esc before the mouse has moved ends the drag as well`() {
        start(listOf("(Project | Gradle)"))
        val header = header("Project")
        press(windows[0], header)
        assertFalse("there is nothing to see yet, so others may want it", kept { escape() })
        assertTrue("the IDE would begin a drag of its own", kept { move(windows[0], Point(2000, 900)) })
        release(windows[0], Point(2000, 900))
        flush()
        assertEquals("[*(Project | Gradle)]", shown)

        drag(windows[0], header, Point(2000, 900))
        assertEquals("the next one works", "[*Gradle] [*Project]", shown)
    }

    fun `test Esc ends the drag of a window that the IDE floats`() {
        start(listOf("(Project | Gradle)"))
        val window = floating("Terminal", Rectangle(200, 200, 300, 250))
        val pointer = SystemPointer(Point(210, 210), down = true)
        moved(window)
        escape()
        pointer.at = Point(1010, 300)
        moved(window)
        pointer.awaitTicks()
        assertNull(preview(windows[0]))
        pointer.down = false
        pointer.awaitTicks()
        assertEquals("[*(Project | Gradle)]", shown)

        pointer.down = true
        moved(window)
        pointer.awaitTicks()
        assertNotNull("the next drag is a new one", preview(windows[0]))
        pointer.down = false
        pointer.awaitTicks()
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

    fun `test a tool window dragged to another palette`() {
        two()
        drag(windows[0], header("Project"), Point(2200, 1030))
        assertEquals("[*Gradle] [*(Terminal / Project)]", shown)
    }

    fun `test a tool window dragged within its own palette`() {
        start(listOf("(Project | Gradle)"))
        drag(windows[0], header("Project"), Point(1450, 530))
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

    fun `test the only tool window of a palette takes its window along as it is`() {
        start(listOf("Project"), listOf("(Gradle | ~Project)"))
        windows[1].frame.setBounds(2000, 600, 400, 436)
        repeat(3) {
            val header = header("Project")
            drag(windows[0], header, Point(header.x + if (it == 1) -600 else 600, header.y + 500))
        }
        assertEquals("[*Project] [*(Gradle | ~Project)]", shown)
        assertEquals(Rectangle(1600, 1600, 600, 436), windows[0].frame.bounds)
        assertEquals(Rectangle(2000, 600, 400, 436), windows[1].frame.bounds)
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
        assertTrue("the IDE would take it for a drag of its own", kept { move(windows[0], Point(2030, 800)) })
        release(windows[0], Point(2030, 800))
        flush()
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
        val pointer = SystemPointer(Point(210, 210), down = false)
        moved(window)
        assertNull("something else moved it", preview(windows[0]))

        pointer.down = true
        moved(window)
        pointer.at = Point(1010, 300)
        pointer.awaitTicks()
        assertNotNull(preview(windows[0]))
        assertEquals("nothing happens yet", "[*(Project | Gradle)]", shown)

        pointer.down = false
        pointer.awaitTicks()
        assertEquals("[*((Terminal | Project) | Gradle)]", shown)
        assertEquals("palette", where("Terminal"))
        palettes.close(1)
        assertEquals("main BOTTOM hidden", where("Terminal"))
        assertEquals("it lived in a window before", ToolWindowType.WINDOWED, manager.getToolWindow("Terminal")!!.type)
    }

    fun `test resizing a window until it touches a palette doesn't join them`() {
        for (steps in listOf(listOf(1604), listOf(1680, 1604), listOf(1680, 1650, 1604), listOf(1680, 1700, 1604))) {
            start(listOf("(Project | Gradle)"))
            val window = floating("Terminal", Rectangle(1700, 100, 300, 436))
            val pointer = SystemPointer(Point(1700, 300), down = false)
            moved(window)
            pointer.down = true
            for (x in steps) {
                // Its left edge is pulled.
                window.setBounds(x, 100, 2000 - x, 436)
                pointer.at = Point(x, 300)
                moved(window)
                pointer.awaitTicks()
                assertNull("$steps at $x", preview(windows.last()))
            }
            pointer.down = false
            pointer.awaitTicks()
            assertEquals("$steps", "[*(Project | Gradle)]", shown)
            palettes.close(1)
        }
    }

    fun `test a window that was resized can still be snapped afterwards`() {
        val byRightEdge = Rectangle(200, 200, 450, 250) to listOf(ComponentEvent.COMPONENT_RESIZED)
        val byLeftEdge = Rectangle(150, 200, 350, 250) to listOf(ComponentEvent.COMPONENT_MOVED, ComponentEvent.COMPONENT_RESIZED)
        for ((bounds, events) in listOf(byRightEdge, byLeftEdge)) {
            start(listOf("(Project | Gradle)"))
            val window = floating("Terminal", Rectangle(200, 200, 300, 250))
            val pointer = SystemPointer(Point(500, 300), down = false)
            moved(window)
            pointer.down = true
            window.bounds = bounds
            for (id in events) IdeEventQueue.getInstance().dispatchEvent(ComponentEvent(window, id))
            pointer.at = Point(1010, 300)
            pointer.awaitTicks()
            assertNull("$bounds", preview(windows.last()))
            pointer.down = false
            pointer.awaitTicks()
            assertEquals("[*(Project | Gradle)]", shown)

            pointer.at = Point(210, 210)
            pointer.down = true
            moved(window)
            pointer.at = Point(1010, 300)
            pointer.awaitTicks()
            pointer.down = false
            pointer.awaitTicks()
            assertEquals("$bounds", "[*((Terminal | Project) | Gradle)]", shown)
            palettes.close(1)
            PaletteStore.getInstance(project).loadState(PaletteState())
        }
    }

    fun `test a release that Java never reports ends the drag`() {
        start(listOf("(Project | Gradle)"))
        val window = floating("Terminal", Rectangle(200, 200, 300, 250))
        press(windows[0], header("Project"))
        move(windows[0], Point(1500, 300))
        assertNotNull(preview(windows[0]))
        send(windows[0], MouseEvent.MOUSE_MOVED, Point(1510, 300), 0, 0, false)
        assertNull(preview(windows[0]))

        val pointer = SystemPointer(Point(210, 210), down = true)
        moved(window)
        pointer.at = Point(1010, 300)
        pointer.awaitTicks()
        assertNotNull("the next one works", preview(windows[0]))
        pointer.down = false
        pointer.awaitTicks()
        pointer.assertQuiet()
    }

    fun `test something can be dropped on a window that the IDE floats`() {
        start(listOf("(Project | Gradle)"))
        floating("Terminal", Rectangle(2000, 600, 300, 250))
        drag(windows[0], header("Project"), Point(2290, 750))
        assertEquals("[*Gradle] [*(Terminal | Project)]", shown)
        assertEquals("where that window was", Rectangle(2000, 600, 300, 250), windows[1].startBounds)
    }

    fun `test the window that came to the front last is the one that is dropped on`() {
        fun openedOnTop(window: Window, id: Int) = IdeEventQueue.getInstance().dispatchEvent(WindowEvent(window, id))
        for (paletteLast in listOf(true, false)) {
            two()
            val other = floating("Problems", Rectangle(2000, 600, 400, 436))
            val inOrder = listOf(other to WindowEvent.WINDOW_ACTIVATED, windows[1].frame to WindowEvent.WINDOW_OPENED)
            for ((window, id) in if (paletteLast) inOrder else inOrder.reversed()) openedOnTop(window, id)
            drag(windows[0], header("Project"), Point(2200, 1030))
            assertEquals(if (paletteLast) "[*Gradle] [*(Terminal / Project)]" else "[*Gradle] [*Terminal] [*(Problems / Project)]", shown)
        }
    }

    // The main window: a toolbar above 40, a status bar below 840, and the strips of buttons left of 40 and right of 960.

    fun `test dropped at the left of the main window it docks there`() = docks(Point(60, 200), "main LEFT")
    fun `test dropped at the lower left it shares that side with what is there`() = docks(Point(60, 700), "main LEFT split", beside = "Project")
    fun `test dropped on the strip of buttons it docks at that side`() = docks(Point(20, 200), "main LEFT")
    fun `test dropped at the right above an open bottom it leaves that alone`() = docks(Point(930, 200), "main RIGHT", beside = "Terminal")
    fun `test dropped at the bottom it docks there`() = docks(Point(300, 800), "main BOTTOM")
    fun `test dropped at the bottom right it shares that side with what is there`() = docks(Point(800, 800), "main BOTTOM split", beside = "Terminal")
    fun `test dropped in the middle it goes to its old place`() = docks(Point(500, 300), "main RIGHT")

    /** And the preview was right about it. */
    private fun docks(to: Point, place: String, beside: String? = null) {
        beside?.let { manager.getToolWindow(it)!!.show() }
        start(listOf("(Structure | Gradle)"))
        main.isOpen = true
        layoutMain()
        press(windows[0], header("Gradle"))
        move(windows[0], to)
        val promised = previewIn(main)
        release(windows[0], to)
        flush()
        layoutMain()
        assertEquals(place, where("Gradle"))
        val got = (decorator("Gradle") as JComponent).boundsOnScreen()
        // The divider between two that share a side takes a pixel.
        assertTrue("$promised, not $got", promised!!.contains(got) && promised.width - got.width <= 1 && promised.height - got.height <= 1)
        beside?.let { assertTrue(manager.getToolWindow(it)!!.isVisible) }
    }

    fun `test the toolbar and the status bar of the main window take nothing`() {
        for (to in listOf(Point(500, 20), Point(500, 860))) {
            start(listOf("(Project | Gradle)"))
            main.isOpen = true
            layoutMain()
            press(windows.last(), header("Gradle"))
            move(windows.last(), to)
            assertNull(previewIn(main))
            release(windows.last(), to)
            flush()
            assertEquals("a palette of its own", listOf("Project", "Gradle"), palettes.state.open.map { it.front!!.root.text() })
            palettes.state.open.forEach { palettes.close(it.id) }
        }
    }

    fun `test a tab with several tool windows covers the whole main window and sends them home`() {
        start(listOf("*(Project | Gradle)", "Terminal"))
        main.isOpen = true
        layoutMain()
        press(windows[0], tab(0))
        move(windows[0], Point(60, 200))
        assertEquals(Rectangle(0, 40, 1000, 800), previewIn(main))
        release(windows[0], Point(60, 200))
        flush()
        assertWhere("Project" to "main LEFT", "Gradle" to "main RIGHT")
    }

    fun `test a header dragged from the main window lands in a palette`() {
        start(listOf("Project"))
        main.isOpen = true
        manager.getToolWindow("Gradle")!!.show()
        flush()
        layoutMain()
        val from = header("Gradle", main)
        assertFalse("the IDE has to see it", kept { press(main, from) })
        assertFalse(kept { move(main, Point(1590, 300)) })
        assertNotNull(preview(windows[0]))
        release(main, Point(1590, 300))
        flush()
        assertEquals("[*(Project | Gradle)]", shown)
        assertEquals("palette", where("Gradle"))
    }

    fun `test the IDE's settings for dragging by the header count here too`() {
        start(listOf("(Project | Gradle)"))
        val header = header("Gradle")
        AdvancedSettings.getInstance().setSetting("ide.tool.window.header.dnd", false, AdvancedSettingType.Bool)
        try {
            drag(windows[0], header, Point(2000, 900))
            assertEquals("off", "[*(Project | Gradle)]", shown)
        } finally {
            AdvancedSettings.getInstance().setSetting("ide.tool.window.header.dnd", true, AdvancedSettingType.Bool)
        }

        val settings = UISettings.getInstance()
        settings.dndWithPressedAltOnly = true
        try {
            drag(windows[0], header, Point(2000, 900))
            assertEquals("only with Alt", "[*(Project | Gradle)]", shown)
            drag(windows[0], header, Point(2000, 900), alt = true)
            assertEquals("[*Project] [*Gradle]", shown)
            drag(windows[0], tab(0), tab(0).apply { translate(100, 100) })
            assertEquals("a tab isn't a tool window", Point(1100, 200), windows[0].frame.location)
        } finally {
            settings.dndWithPressedAltOnly = false
        }
    }

    fun `test a call that is missing in a later IDE costs the palettes and not the mouse`() {
        start(listOf("(Project | Gradle)"))
        palettes.dragging.systemPointer = { throw NoSuchMethodError("moved in 263") }
        moved(windows[0].frame)
        flush()
        assertEquals("closed [*(Project | Gradle)]", shown)
        assertWhere("Project" to "main LEFT hidden", "Gradle" to "main RIGHT hidden")
        palettes.dragging.systemPointer = { fail("it shouldn't ask again"); null }
        moved(floating("Terminal", Rectangle(200, 200, 300, 250)))
    }

    fun `test a palette that closes in the middle of a drag loses nothing`() {
        two()
        press(windows[0], header("Project"))
        move(windows[0], Point(2010, 800))
        palettes.close(2)
        release(windows[0], Point(2010, 800))
        flush()
        assertEquals("the place is gone", "[*Gradle] closed [*Terminal] [*Project]", shown)

        two()
        press(windows[0], header("Project"))
        move(windows[0], Point(2010, 800))
        palettes.close(1)
        release(windows[0], Point(2010, 800))
        flush()
        assertTrue(shown, "Project" in shown && "Gradle" in shown)
        assertEquals("palette", where("Terminal"))
    }

    fun `test nothing is draggable with the feature off`() {
        toggle(false)
        val window = floating("Terminal", Rectangle(200, 200, 300, 250))
        palettes.dragging.systemPointer = { fail("it shouldn't even ask"); null }
        moved(window)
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
    private fun layoutMain() {
        layout(main.rootPane)
        // The splitters of the IDE size their parts on the way, so the second time is the one that counts.
        layout(main.rootPane)
    }

    /** What macOS says about the mouse. The palettes ask for it every now and then while a window is dragged. */
    private inner class SystemPointer(var at: Point, var down: Boolean) {
        private var asked = 0

        init {
            layoutAll()
            palettes.dragging.systemPointer = {
                asked++
                Pointer(at, down, shift = false)
            }
        }

        /** Until it has seen the latest. After a drag nobody asks any more. */
        fun awaitTicks() {
            val before = asked
            val dragging = Dragging::class.java.getDeclaredField("drag").apply { isAccessible = true }
            PlatformTestUtil.waitWithEventsDispatching("nobody asked", { asked >= before + 2 || dragging.get(palettes.dragging) == null }, 5)
            flush()
        }

        fun assertQuiet() {
            val before = asked
            PlatformTestUtil.waitForAlarm(150)
            assertEquals("somebody still asks", before, asked)
        }
    }

    private fun strip(window: Int) = windows[window].frame.location.apply { translate(windows[window].frame.width - 20, 15) }
    private fun tab(index: Int): Point {
        layoutAll()
        return (windows[0].content as PaletteView).strip.tabs[index].boundsOnScreen().let { Point(it.x + 12, it.y + 12) }
    }

    /** Any place on the header that the IDE would let you drag it by. */
    private fun header(id: String, window: JFrame? = null): Point {
        layoutAll()
        val decorator = decorator(id)
        val grip = UIUtil.uiTraverser(decorator).filter(JComponent::class.java).first { PlatformInternals.draggableAt(it)?.id == id && it.componentCount == 0 }!!
        val point = center(grip)
        val root = (window ?: SwingUtilities.getWindowAncestor(grip) as JFrame).rootPane
        val local = Point(point).also { SwingUtilities.convertPointFromScreen(it, root) }
        assertSame("the header of $id can't be reached", grip, SwingUtilities.getDeepestComponentAt(root, local.x, local.y))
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

    private fun preview(window: FakeWindow): Rectangle? = previewIn(window.frame)
    private fun previewIn(frame: JFrame): Rectangle? = (frame.glassPane as JComponent).components.singleOrNull()?.let { (it as JComponent).boundsOnScreen() }

    private fun drag(window: FakeWindow, from: Point, to: Point, shift: Boolean = false, alt: Boolean = false) {
        press(window, from, shift, alt)
        move(window, Point((from.x + to.x) / 2, (from.y + to.y) / 2), shift, alt)
        move(window, to, shift, alt)
        release(window, to, shift, alt)
        flush()
        layoutAll()
    }

    private fun press(window: FakeWindow, at: Point, shift: Boolean = false, alt: Boolean = false) = press(window.frame, at, shift, alt)
    private fun move(window: FakeWindow, at: Point, shift: Boolean = false, alt: Boolean = false) = move(window.frame, at, shift, alt)
    private fun release(window: FakeWindow, at: Point, shift: Boolean = false, alt: Boolean = false) = release(window.frame, at, shift, alt)
    private fun send(window: FakeWindow, id: Int, at: Point, modifiers: Int, button: Int, shift: Boolean) = send(window.frame, id, at, modifiers, button, shift, false)

    private fun press(window: JFrame, at: Point, shift: Boolean = false, alt: Boolean = false) = send(window, MouseEvent.MOUSE_PRESSED, at, InputEvent.BUTTON1_DOWN_MASK, MouseEvent.BUTTON1, shift, alt)
    private fun move(window: JFrame, at: Point, shift: Boolean = false, alt: Boolean = false) = send(window, MouseEvent.MOUSE_DRAGGED, at, InputEvent.BUTTON1_DOWN_MASK, 0, shift, alt)
    private fun release(window: JFrame, at: Point, shift: Boolean = false, alt: Boolean = false) = send(window, MouseEvent.MOUSE_RELEASED, at, 0, MouseEvent.BUTTON1, shift, alt)

    private fun send(source: JFrame, id: Int, at: Point, modifiers: Int, button: Int, shift: Boolean, alt: Boolean) {
        val all = modifiers or (if (shift) InputEvent.SHIFT_DOWN_MASK else 0) or if (alt) InputEvent.ALT_DOWN_MASK else 0
        IdeEventQueue.getInstance().dispatchEvent(
            MouseEvent(source, id, System.currentTimeMillis(), all, at.x - source.x, at.y - source.y, at.x, at.y, 1, false, button),
        )
    }

    private fun escape() = IdeEventQueue.getInstance().dispatchEvent(
        KeyEvent(windows[0].frame, KeyEvent.KEY_PRESSED, System.currentTimeMillis(), 0, KeyEvent.VK_ESCAPE, KeyEvent.CHAR_UNDEFINED),
    )

    /** Whether the event was kept from everyone else. */
    private fun kept(send: () -> Unit): Boolean {
        var heard = false
        val listener = Disposer.newDisposable(testRootDisposable)
        IdeEventQueue.getInstance().addDispatcher(object : IdeEventQueue.NonLockedEventDispatcher {
            override fun dispatch(e: AWTEvent): Boolean {
                heard = heard || e is InputEvent
                return true
            }
        }, listener)
        send()
        Disposer.dispose(listener)
        return !heard
    }
}
