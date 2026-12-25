package dev.toolbelt.panel

import com.intellij.notification.Notification
import com.intellij.notification.Notifications
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.ProjectCloseListener
import com.intellij.openapi.wm.ToolWindowAnchor
import com.intellij.openapi.wm.ToolWindowType
import java.awt.Rectangle

class ControlPanelTest : PanelTestCase() {
    fun `test tool windows sit side by side in the panel and leave the main window`() {
        show("Project")
        panel.moveIn("Project")
        panel.moveIn("Terminal")
        panel.moveIn("Gradle")

        assertWhere("Project" to "panel LEFT", "Terminal" to "panel RIGHT", "Gradle" to "panel BOTTOM", "Problems" to "main BOTTOM hidden")
        assertEquals(1, windows.size)
    }

    fun `test closing the panel puts everything back where it was, hidden`() {
        manager.getToolWindow("Terminal")!!.setType(ToolWindowType.SLIDING, null)
        manager.getToolWindow("Terminal")!!.setAutoHide(true)
        manager.setVisibleOnLargeStripe("Gradle", false)
        manager.hideToolWindow("Gradle", removeFromStripe = true)
        flush()
        val before = homes()

        listOf("Project", "Structure", "Terminal", "Gradle").forEach(panel::moveIn)
        flush()
        assertEquals("panel RIGHT", where("Structure"))
        windows.single().close()
        flush()

        assertEquals(before, homes())
        assertWhere(
            "Project" to "main LEFT hidden", "Structure" to "main LEFT split hidden", "Terminal" to "main BOTTOM hidden",
            "Gradle" to "main RIGHT hidden, no button",
        )
        assertFalse(panel.isOpen)
        assertFalse(panel.state.open)
        assertEquals("nothing is left to put back", emptyList<Home>(), panel.state.homes)
    }

    fun `test opening it again restores the tabs`() {
        twoTabs()
        panel.close()
        flush()
        assertWhere("Project" to "main LEFT hidden", "Terminal" to "main BOTTOM hidden", "Gradle" to "main RIGHT hidden")

        panel.open()

        assertEquals(listOf("Tab 1", "Tab 2"), tabNames)
        assertWhere("Project" to "panel RIGHT", "Gradle" to "panel LEFT", "Terminal" to "panel RIGHT hidden, no button")
        assertTrue(windows.last().focused)
        panel.open()
        assertEquals("a second time brings it to the front", 1, windows.last().broughtToFront)
    }

    fun `test each tab shows its own tool windows, and shares one with another tab`() {
        twoTabs()
        assertWhere("Gradle" to "panel LEFT", "Project" to "panel RIGHT", "Terminal" to "panel RIGHT hidden, no button")

        panel.select(0)
        assertWhere("Project" to "panel LEFT", "Terminal" to "panel RIGHT", "Gradle" to "panel LEFT hidden, no button")

        panel.selectNext(1)
        assertWhere("Gradle" to "panel LEFT", "Project" to "panel RIGHT", "Terminal" to "panel RIGHT hidden, no button")
        panel.selectNext(1)
        assertEquals(0, panel.state.selected)
    }

    fun `test opening a tool window that is only in another tab brings that tab to the front`() {
        twoTabs()

        manager.getToolWindow("Terminal")!!.activate(null)
        flush()

        assertEquals(0, panel.state.selected)
        assertWhere("Project" to "panel LEFT", "Terminal" to "panel RIGHT", "Gradle" to "panel LEFT hidden, no button")
        panel.select(1)
        assertWhere("Gradle" to "panel LEFT", "Project" to "panel RIGHT")
        panel.select(0)

        show("Problems")
        assertEquals("one that is in no tab opens in the main window", "main BOTTOM", where("Problems"))
        assertEquals(0, panel.state.selected)
    }

    fun `test dragging one out takes it out of every tab`() {
        twoTabs()

        drop("Project", "root", ToolWindowAnchor.BOTTOM)

        assertFalse(panel.state.holds("Project"))
        assertEquals("main BOTTOM", where("Project"))
        panel.select(0)
        assertWhere("Project" to "main BOTTOM", "Terminal" to "panel RIGHT")
        panel.close()
        assertEquals("it stays where it was dropped", "main BOTTOM", where("Project"))
    }

    fun `test one that is dragged in joins the tab and goes home afterwards`() {
        panel.open()
        show("Gradle")

        drop("Gradle", PANEL_PANE, ToolWindowAnchor.BOTTOM, split = true)

        assertEquals(Seat("Gradle", Side.BOTTOM, true, 0, true), panel.state.current!!.seat("Gradle"))
        assertEquals("panel BOTTOM split", where("Gradle"))
        panel.close()
        assertEquals("main RIGHT hidden", where("Gradle"))
    }

    fun `test moving and hiding inside the panel is remembered`() {
        twoTabs()
        drop("Gradle", PANEL_PANE, ToolWindowAnchor.BOTTOM)
        manager.hideToolWindow("Project", false)
        flush()

        panel.select(0)
        panel.select(1)

        assertWhere("Gradle" to "panel BOTTOM", "Project" to "panel RIGHT hidden")
    }

    fun `test removing the button takes it out of this tab only`() {
        twoTabs()
        manager.hideToolWindow("Project", removeFromStripe = true)
        manager.hideToolWindow("Gradle", removeFromStripe = true)
        flush()

        assertEquals(emptyList<Seat>(), panel.state.current!!.seats)
        assertWhere("Project" to "panel LEFT hidden, no button", "Gradle" to "main RIGHT hidden")
        panel.select(0)
        assertEquals("panel LEFT", where("Project"))
    }

    fun `test one that is made to float leaves the panel but stays open`() {
        twoTabs()

        manager.setToolWindowType("Gradle", ToolWindowType.FLOATING)
        flush()

        assertFalse(panel.state.holds("Gradle"))
        assertEquals("main RIGHT", where("Gradle"))
        assertEquals(ToolWindowType.FLOATING, manager.getToolWindow("Gradle")!!.type)
    }

    fun `test moving one back shows it where it was`() {
        twoTabs()

        panel.moveOut("Project")
        flush()

        assertEquals("main LEFT", where("Project"))
        assertFalse(panel.state.holds("Project"))
        assertFalse(panel.isInPanel("Project"))
    }

    fun `test one that isn't there yet keeps its place and appears when it turns up`() {
        register("Run", ToolWindowAnchor.BOTTOM, available = false)
        panel.open()
        seat("Run", "Logcat", "Project")

        assertWhere("Project" to "panel BOTTOM", "Logcat" to "nowhere")
        manager.getToolWindow("Run")!!.isAvailable = true
        flush()
        assertEquals("panel LEFT", where("Run"))

        register("Logcat", ToolWindowAnchor.BOTTOM)
        flush()
        assertEquals("panel RIGHT", where("Logcat"))

        manager.getToolWindow("Run")!!.isAvailable = false
        flush()
        assertTrue(panel.state.current!!.seat("Run")!!.visible)
        manager.getToolWindow("Run")!!.isAvailable = true
        flush()
        assertEquals("panel LEFT", where("Run"))

        panel.close()
        assertWhere("Run" to "main BOTTOM hidden", "Logcat" to "main BOTTOM hidden")
    }

    fun `test one that is registered again comes back to the panel`() {
        panel.moveIn("Gradle")
        @Suppress("DEPRECATION") manager.unregisterToolWindow("Gradle")
        flush()
        assertTrue(panel.state.holds("Gradle"))

        register("Gradle", ToolWindowAnchor.RIGHT)
        flush()
        assertEquals("panel LEFT", where("Gradle"))

        @Suppress("DEPRECATION") manager.unregisterToolWindow("Gradle")
        panel.close()
        register("Gradle", ToolWindowAnchor.RIGHT)
        assertEquals("main RIGHT hidden", where("Gradle"))
    }

    fun `test restoring a layout from before the panel leaves the panel alone`() {
        val old = manager.getLayout().copy()
        old.getInfo("Project")!!.anchor = ToolWindowAnchor.RIGHT
        old.getInfo("Problems")!!.isVisible = true
        twoTabs()

        manager.setLayout(old)
        flush()

        assertWhere("Gradle" to "panel LEFT", "Project" to "panel RIGHT", "Terminal" to "panel RIGHT hidden, no button", "Problems" to "main BOTTOM")
        panel.close()
        assertEquals("its home is the one in that layout", "main RIGHT hidden", where("Project"))
    }

    fun `test a layout from when the panel was open doesn't strand a tool window once it is closed`() {
        twoTabs()
        val old = manager.getLayout().copy()
        panel.close()
        flush()

        manager.setLayout(old)
        flush()

        assertWhere("Gradle" to "main RIGHT hidden", "Project" to "main LEFT hidden", "Terminal" to "main BOTTOM hidden")
    }

    fun `test hiding all tool windows to see more code keeps the panel as it is`() {
        twoTabs()
        show("Problems")

        // The action itself. It asks the IDE for the frame that has the focus, and there is none here.
        val layout = manager.getLayout().copy()
        listOf("Problems", "Gradle", "Project").forEach { manager.hideToolWindow(it, false) }
        manager.layoutToRestoreLater = layout
        flush()

        assertWhere("Problems" to "main BOTTOM hidden", "Gradle" to "panel LEFT", "Project" to "panel RIGHT")
        manager.hideToolWindow("Gradle", false)
        flush()
        assertEquals("hiding one by hand still works", "panel LEFT hidden", where("Gradle"))
    }

    fun `test closing a tab sends back what no other tab has`() {
        twoTabs()

        panel.closeTab(1)
        flush()
        assertWhere("Gradle" to "main RIGHT hidden", "Project" to "panel LEFT", "Terminal" to "panel RIGHT")

        panel.closeTab(0)
        flush()
        assertWhere("Project" to "main LEFT hidden", "Terminal" to "main BOTTOM hidden")
        assertFalse("closing the last tab closes the panel", panel.isOpen || windows.last().isOpen)

        panel.open()
        assertEquals(listOf("Tab 1"), tabNames)
        assertEquals(emptyList<Seat>(), panel.state.current!!.seats)
    }

    fun `test switching the feature off empties the panel, and switching it on brings it back`() {
        twoTabs()

        toggle(false)
        assertFalse(windows.last().isOpen)
        assertWhere("Gradle" to "main RIGHT hidden", "Project" to "main LEFT hidden", "Terminal" to "main BOTTOM hidden")

        toggle(true)
        assertTrue(panel.isOpen)
        assertWhere("Gradle" to "panel LEFT", "Project" to "panel RIGHT")

        panel.close()
        toggle(false)
        toggle(true)
        assertFalse("one that was closed stays closed", panel.isOpen)
    }

    fun `test the project is saved with every tool window at home, and gets its panel back`() {
        twoTabs()

        ApplicationManager.getApplication().messageBus.syncPublisher(ProjectCloseListener.TOPIC).projectClosingBeforeSave(project)
        assertWhere("Gradle" to "main RIGHT hidden", "Project" to "main LEFT hidden", "Terminal" to "main BOTTOM hidden")
        assertTrue("it was open", panel.state.open)

        flush()
        assertWhere("Gradle" to "panel LEFT", "Project" to "panel RIGHT")
    }

    fun `test after a crash the panel opens as it was`() {
        twoTabs()
        // What is on disk: the IDE's layout with tool windows in our pane, and our state. There is no window yet.
        val saved = panel.state
        val layout = manager.getLayout().copy()
        panel.close()
        flush()
        PanelStore.getInstance(project).loadState(saved)
        manager.setLayout(layout)

        panel.restore()
        flush()

        assertWhere("Gradle" to "panel LEFT", "Project" to "panel RIGHT", "Terminal" to "panel RIGHT hidden, no button")
        assertFalse("the panel shouldn't take the focus when the project opens", windows.last().focused)
        panel.close()
        assertWhere("Gradle" to "main RIGHT hidden", "Project" to "main LEFT hidden", "Terminal" to "main BOTTOM hidden")
    }

    fun `test a window that the IDE closes by itself loses nothing`() {
        twoTabs()

        windows.last().vanish()
        flush()

        assertFalse(panel.isOpen)
        assertWhere("Gradle" to "main RIGHT hidden", "Project" to "main LEFT hidden", "Terminal" to "main BOTTOM hidden")
        panel.open()
        assertWhere("Gradle" to "panel LEFT", "Project" to "panel RIGHT")
    }

    fun `test it says so when this IDE can't open one`() {
        val told = mutableListOf<String>()
        project.messageBus.connect(testRootDisposable).subscribe(Notifications.TOPIC, object : Notifications {
            override fun notify(notification: Notification) {
                told += notification.content
            }
        })
        panel.opener = PanelWindow.Opener { _, _, _, _, _, _ -> throw NoSuchMethodError("moved in 263") }

        panel.moveIn("Project")
        flush()

        assertEquals(listOf("The control panel can't open in this version of the IDE"), told)
        assertFalse(panel.isOpen)
        assertEquals("main LEFT hidden", where("Project"))
    }

    fun `test a project without a panel starts from the last one used`() {
        twoTabs()
        panel.rename(0, "Build")
        panel.close()
        PanelStore.getInstance(project).loadState(PanelState())

        panel.restore()
        assertFalse("but doesn't open by itself", panel.isOpen)
        panel.open()

        assertEquals(listOf("Build", "Tab 2"), tabNames)
        assertWhere("Gradle" to "panel LEFT", "Project" to "panel RIGHT")
        assertEquals(Rectangle(10, 20, 300, 400), windows.last().startBounds)
    }

    fun `test sizes in the panel don't change those in the main window`() {
        val layout = manager.getLayout()
        layout.setUnifiedAnchorWeight(ToolWindowAnchor.BOTTOM, 0.25f)
        layout.getInfo("Terminal")!!.weight = 0.2f
        panel.open()
        panel.moveIn("Terminal")

        // What the IDE does when a tool window in the panel changes size.
        manager.getLayout().setUnifiedAnchorWeight(ToolWindowAnchor.BOTTOM, 0.9f)
        manager.getLayout().getInfo("Terminal")!!.weight = 0.9f
        project.messageBus.syncPublisher(com.intellij.openapi.wm.ex.ToolWindowManagerListener.TOPIC).stateChanged(
            manager, manager.getToolWindow("Terminal")!!,
            com.intellij.openapi.wm.ex.ToolWindowManagerListener.ToolWindowManagerEventType.MovedOrResized,
        )

        assertEquals(0.25f, manager.getLayout().getUnifiedAnchorWeight(ToolWindowAnchor.BOTTOM))
        drop("Terminal", "root", ToolWindowAnchor.BOTTOM)
        assertEquals("one that is dragged out leaves its size behind", 0.2f, manager.getLayout().getInfo("Terminal")!!.weight)
    }

    /** Tab 1 has Project left and Terminal right. Tab 2, which is showing, has Gradle left and Project right. */
    private fun twoTabs() {
        panel.moveIn("Project")
        panel.moveIn("Terminal")
        panel.addTab()
        panel.moveIn("Gradle")
        panel.moveIn("Project")
        flush()
    }

    private fun seat(vararg ids: String) {
        val tab = ids.fold(panel.state) { state, id -> state.withSeat(id) }
        panel.close()
        PanelStore.getInstance(project).loadState(tab.copy(open = false))
        panel.open()
        flush()
    }

    /** With the order as a rank. The IDE renumbers the buttons it makes room between. */
    private fun homes(): List<Home> {
        val ranks = HashMap<Side, Int>()
        return ToolWindows(manager).places().values.map { it.home }.sortedWith(compareBy({ it.side }, { it.order }))
            .map { it.copy(order = ranks.merge(it.side, 1, Int::plus)!!) }
    }
}
