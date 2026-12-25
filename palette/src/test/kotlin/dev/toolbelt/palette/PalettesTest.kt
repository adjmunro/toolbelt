package dev.toolbelt.palette

import com.intellij.notification.Notification
import com.intellij.notification.Notifications
import com.intellij.openapi.ui.Splitter
import com.intellij.openapi.wm.ToolWindowAnchor
import com.intellij.openapi.wm.ToolWindowType
import com.intellij.openapi.wm.ex.ToolWindowManagerListener
import com.intellij.openapi.wm.ex.ToolWindowManagerListener.ToolWindowManagerEventType
import com.intellij.util.ui.UIUtil
import java.awt.Rectangle

class PalettesTest : PaletteTestCase() {
    fun `test tool windows share a palette and leave the main window`() {
        manager.getToolWindow("Project")!!.show()
        palettes.moveIn("Project")
        palettes.moveIn("Terminal")
        palettes.moveIn("Gradle")

        assertEquals("[*((Project / Gradle) | Terminal)]", shown)
        assertWhere("Project" to "palette", "Terminal" to "palette", "Gradle" to "palette", "Problems" to "main BOTTOM hidden")
        assertEquals(1, windows.size)
        windows.single().layout()
        assertEquals("the cells fill the window", 600, cellShowing("Project")!!.width + cellShowing("Terminal")!!.width + 1)
    }

    fun `test closing a palette puts everything back where it was, hidden`() {
        manager.getToolWindow("Terminal")!!.setType(ToolWindowType.SLIDING, null)
        manager.getToolWindow("Terminal")!!.setAutoHide(true)
        manager.hideToolWindow("Gradle", removeFromStripe = true)
        flush()
        val before = homes()

        listOf("Project", "Structure", "Terminal", "Gradle").forEach(palettes::moveIn)
        flush()
        assertEquals("palette", where("Structure"))
        windows.single().close()
        flush()

        assertEquals(before, homes())
        assertWhere(
            "Project" to "main LEFT hidden", "Structure" to "main LEFT split hidden", "Terminal" to "main BOTTOM hidden",
            "Gradle" to "main RIGHT hidden, no button",
        )
        assertEquals("nothing is left to put back", emptyList<Home>(), palettes.state.homes)
    }

    fun `test a closed palette can be opened again with its tabs`() {
        start(listOf("(Project | Terminal)", "*Gradle"))
        windows.last().frame.bounds = Rectangle(7, 8, 500, 400)
        palettes.close(1)
        assertEquals("closed [(Project | Terminal), *Gradle]", shown)
        assertWhere("Project" to "main LEFT hidden", "Terminal" to "main BOTTOM hidden", "Gradle" to "main RIGHT hidden")

        palettes.reopen(1)

        assertEquals("[(Project | Terminal), *Gradle]", shown)
        assertWhere("Gradle" to "palette", "Project" to "palette hidden", "Terminal" to "palette hidden")
        assertEquals(Rectangle(7, 8, 500, 400), windows.last().startBounds)
        assertTrue(windows.last().focused)
    }

    fun `test each tab shows its own tool windows, and shares one with another tab`() {
        start(listOf("(Project | Terminal)", "*(Gradle / Project)"))
        assertWhere("Gradle" to "palette", "Project" to "palette", "Terminal" to "palette hidden")
        assertNotNull(cellShowing("Project"))

        palettes.select(1)
        assertWhere("Project" to "palette", "Terminal" to "palette", "Gradle" to "palette hidden")
        assertNotNull(cellShowing("Project"))
        assertNull(cellShowing("Gradle"))

        palettes.selectNext(1)
        assertEquals("[(Project | Terminal), *(Gradle / Project)]", shown)
        palettes.selectNext(1)
        assertEquals("[*(Project | Terminal), (Gradle / Project)]", shown)
    }

    fun `test opening a tool window that is only in another tab brings that tab to the front`() {
        start(listOf("(Project | Terminal)", "*(Gradle / Project)"))

        manager.getToolWindow("Terminal")!!.activate(null)
        flush()
        assertEquals("[*(Project | Terminal), (Gradle / Project)]", shown)
        assertWhere("Project" to "palette", "Terminal" to "palette", "Gradle" to "palette hidden")

        manager.getToolWindow("Problems")!!.show()
        flush()
        assertEquals("one that is in no tab opens in the main window", "main BOTTOM", where("Problems"))
    }

    fun `test hiding one gives its space away, and opening it brings it back to the same place`() {
        start(listOf("(Project | Terminal)"))
        manager.hideToolWindow("Project", false)
        flush()

        assertEquals("[*(~Project | Terminal)]", shown)
        windows.single().layout()
        assertEquals(600, cellShowing("Terminal")!!.width)

        manager.hideToolWindow("Terminal", false)
        flush()
        assertNull("the text says how to go on", (windows.single().content as PaletteView).front)

        manager.getToolWindow("Project")!!.activate(null)
        flush()
        assertEquals("[*(Project | ~Terminal)]", shown)
        assertEquals("palette", where("Project"))
    }

    fun `test removing its button is no different from hiding it`() {
        start(listOf("(Project | Terminal)"))
        manager.hideToolWindow("Project", removeFromStripe = true)
        flush()
        assertEquals("[*(~Project | Terminal)]", shown)
        assertEquals("palette hidden", where("Project"))
    }

    fun `test the palette used last has a tool window that two show`() {
        start(listOf("(Project | Terminal)"), listOf("(Gradle | Project)"))
        assertSame(windows[1].frame, UIUtil.getWindow(cellShowing("Project")))
        val elsewhere = (windows[0].content as PaletteView).front!!.cells.getValue("Project")
        assertTrue("it keeps its cell", elsewhere.isVisible)
        assertFalse(elsewhere.isHere)

        palettes.bringHere(1, "Project")

        assertSame(windows[0].frame, UIUtil.getWindow(cellShowing("Project")))
        assertEquals("palette", where("Project"))
        palettes.close(1)
        flush()
        assertSame("the other one gets it when that closes", windows[1].frame, UIUtil.getWindow(cellShowing("Project")))
    }

    fun `test moving one back shows it where it was and takes it out of every tab`() {
        start(listOf("(Project | Terminal)", "*(Gradle / Project)"), listOf("(Structure | Project)"))
        palettes.moveOut("Project")
        flush()

        assertEquals("main LEFT", where("Project"))
        assertEquals("[Terminal, *Gradle] [*Structure]", shown)
        assertFalse(palettes.isInPalette("Project"))
    }

    fun `test one dropped at the edge of the main window lives there from then on`() {
        start(listOf("(Project | Terminal)"))
        palettes.drop(Cargo.ToolWindow("Project", 1), Target.Main(Side.BOTTOM, split = true))
        assertEquals("main BOTTOM split", where("Project"))
        assertEquals("[*Terminal]", shown)
        palettes.close(1)
        assertEquals("main BOTTOM split", where("Project"))
    }

    fun `test the IDE's own Move to menu takes it out of every tab`() {
        start(listOf("(Project | Terminal)", "*(Gradle / Project)"))
        // What the menu and a drop on the main window call.
        manager.javaClass.methods.single { it.name.startsWith("setSideToolAndAnchor") }.invoke(manager, "Project", "root", ToolWindowAnchor.BOTTOM, -1, false)
        flush()

        assertEquals("[Terminal, *Gradle]", shown)
        assertEquals("main BOTTOM", where("Project"))
        palettes.close(1)
        assertEquals("it stays where it was put", "main BOTTOM", where("Project"))
    }

    fun `test one that gets a window from the IDE leaves the palette but stays open`() {
        start(listOf("(Project | Gradle)"))
        // Not FLOATING, for which the IDE would open a real window even in a test.
        manager.setToolWindowType("Gradle", ToolWindowType.WINDOWED)
        flush()

        assertEquals("[*Project]", shown)
        assertEquals("main RIGHT", where("Gradle"))
        assertEquals(ToolWindowType.WINDOWED, manager.getToolWindow("Gradle")!!.type)
    }

    fun `test one that isn't there yet keeps its place and appears when it turns up`() {
        register("Run", ToolWindowAnchor.BOTTOM, available = false)
        start(listOf("(Run | (Logcat / Project))"))
        assertWhere("Project" to "palette", "Logcat" to "nowhere")
        windows.single().layout()
        assertEquals("until then the others have its space", 600, cellShowing("Project")!!.width)

        manager.getToolWindow("Run")!!.isAvailable = true
        flush()
        assertEquals("palette", where("Run"))
        assertNotNull(cellShowing("Run"))
        register("Logcat", ToolWindowAnchor.BOTTOM)
        flush()
        assertEquals("palette", where("Logcat"))

        manager.getToolWindow("Run")!!.isAvailable = false
        flush()
        assertNull(cellShowing("Run"))
        assertEquals("[*(Run | (Logcat / Project))]", shown)
        manager.getToolWindow("Run")!!.isAvailable = true
        flush()
        assertEquals("palette", where("Run"))

        palettes.close(1)
        assertWhere("Run" to "main BOTTOM hidden", "Logcat" to "main BOTTOM hidden")
    }

    fun `test one that is registered again comes back to its palette`() {
        start(listOf("(Project | Gradle)"))
        @Suppress("DEPRECATION") manager.unregisterToolWindow("Gradle")
        flush()
        register("Gradle", ToolWindowAnchor.RIGHT)
        flush()
        assertEquals("palette", where("Gradle"))

        @Suppress("DEPRECATION") manager.unregisterToolWindow("Gradle")
        palettes.close(1)
        register("Gradle", ToolWindowAnchor.RIGHT)
        assertEquals("main RIGHT hidden", where("Gradle"))
    }

    fun `test restoring a layout from before leaves the palette alone`() {
        val old = manager.getLayout().copy()
        old.getInfo("Project")!!.anchor = ToolWindowAnchor.RIGHT
        old.getInfo("Problems")!!.isVisible = true
        start(listOf("(Project | Gradle)"))

        manager.setLayout(old)
        flush()

        assertEquals("[*(Project | Gradle)]", shown)
        assertWhere("Gradle" to "palette", "Project" to "palette", "Problems" to "main BOTTOM")
        palettes.close(1)
        assertEquals("its home is the one in that layout", "main RIGHT hidden", where("Project"))
    }

    fun `test a layout from when a palette was open doesn't strand a tool window once it is closed`() {
        start(listOf("(Project | Gradle)"))
        val old = manager.getLayout().copy()
        palettes.close(1)
        flush()
        manager.setLayout(old)
        flush()
        assertWhere("Gradle" to "main RIGHT hidden", "Project" to "main LEFT hidden")
    }

    fun `test hiding all tool windows to see more code keeps the palette as it is`() {
        start(listOf("(Project | Gradle)"))
        manager.getToolWindow("Problems")!!.show()
        flush()

        // What the action does. It asks the IDE for the frame that has the focus, and there is none here.
        val layout = manager.getLayout().copy()
        listOf("Problems", "Gradle", "Project").forEach { manager.hideToolWindow(it, false) }
        manager.layoutToRestoreLater = layout
        flush()

        assertWhere("Problems" to "main BOTTOM hidden", "Gradle" to "palette", "Project" to "palette")
        manager.hideToolWindow("Gradle", false)
        flush()
        assertEquals("hiding one by hand still works", "[*(Project | ~Gradle)]", shown)
    }

    fun `test closing a tab sends back what no other tab has`() {
        start(listOf("(Project | Terminal)", "*(Gradle / Project)"))
        palettes.closeTab(2)
        flush()
        assertWhere("Gradle" to "main RIGHT hidden", "Project" to "palette", "Terminal" to "palette")

        palettes.closeTab(1)
        flush()
        assertWhere("Project" to "main LEFT hidden", "Terminal" to "main BOTTOM hidden")
        assertFalse("closing the last tab closes the palette", windows.last().isOpen)
        assertEquals("and it can come back", "closed [*(Project | Terminal)]", shown)
    }

    fun `test switching the feature off empties the palettes, and switching it on brings them back`() {
        start(listOf("Project"), listOf("(Gradle | Terminal)"))
        toggle(false)
        assertTrue(windows.none { it.isOpen })
        assertWhere("Gradle" to "main RIGHT hidden", "Project" to "main LEFT hidden", "Terminal" to "main BOTTOM hidden")

        toggle(true)
        assertEquals("[*Project] [*(Gradle | Terminal)]", shown)
        assertEquals(2, windows.count { it.isOpen })
        assertWhere("Gradle" to "palette", "Project" to "palette")

        palettes.close(1)
        toggle(false)
        toggle(true)
        assertEquals("one that was closed stays closed", 1, windows.count { it.isOpen })
    }

    fun `test the project is saved with every tool window at home, and gets its palettes back`() {
        start(listOf("(Project | Gradle)"))
        project.aboutToSaveAndClose()
        assertWhere("Gradle" to "main RIGHT hidden", "Project" to "main LEFT hidden")
        assertEquals("they were open", "[*(Project | Gradle)]", shown)

        flush()
        assertWhere("Gradle" to "palette", "Project" to "palette")

        project.aboutToSaveAndClose()
        windows.last().close()
        assertEquals("a window that closes with the project isn't one the user closed", "[*(Project | Gradle)]", shown)
    }

    fun `test after a crash the palettes open as they were`() {
        start(listOf("(Project | Gradle)", "Terminal"))
        // What is on disk: the IDE's layout with tool windows in our panes, and our state. There is no window yet.
        val saved = palettes.state
        val layout = manager.getLayout().copy()
        palettes.close(1)
        flush()
        PaletteStore.getInstance(project).loadState(saved)
        manager.setLayout(layout)

        palettes.restore()
        flush()

        assertEquals("[*(Project | Gradle), Terminal]", shown)
        assertWhere("Gradle" to "palette", "Project" to "palette", "Terminal" to "palette hidden")
        assertFalse("they shouldn't take the focus when the project opens", windows.last().focused)
        palettes.close(1)
        assertWhere("Gradle" to "main RIGHT hidden", "Project" to "main LEFT hidden", "Terminal" to "main BOTTOM hidden")
    }

    fun `test it says so when this IDE can't open one`() {
        val told = mutableListOf<String>()
        project.messageBus.connect(testRootDisposable).subscribe(Notifications.TOPIC, object : Notifications {
            override fun notify(notification: Notification) {
                told += notification.content
            }
        })
        palettes.factory = PaletteWindow.Factory { _, _ -> throw NoSuchMethodError("moved in 263") }

        palettes.moveIn("Project")
        flush()

        assertEquals(listOf("Palettes can't open in this version of the IDE"), told)
        assertEquals("main LEFT hidden", where("Project"))
        toggle(false)
        toggle(true)
        assertEquals("it doesn't try again by itself", 1, told.size)
    }

    fun `test a project without a palette starts from the last ones used`() {
        start(listOf("(Project | Gradle)"), listOf("*Terminal", "Structure"))
        windows[0].frame.setBounds(10, 20, 300, 400)
        palettes.close(1)
        palettes.reopen(1)
        toggle(false)
        PaletteStore.getInstance(project).loadState(PaletteState())
        toggle(true)
        assertEquals("but they don't open by themselves", "", shown)

        palettes.open()
        assertEquals("[*(Project | Gradle)] [*Terminal, Structure]", shown)
        assertWhere("Gradle" to "palette", "Project" to "palette")
        assertTrue(Rectangle(10, 20, 300, 400) in windows.map { it.startBounds })

        palettes.open()
        assertEquals("after that it is a new one", "[*(Project | Gradle)] [*Terminal, Structure] [*-]", shown)
    }

    fun `test dividers are remembered for each tab`() {
        start(listOf("*(Project | Gradle)", "(Terminal / Structure)"))
        val divider = UIUtil.findComponentsOfType(windows.last().content, Splitter::class.java).first { UIUtil.isAncestor(it, cellShowing("Project")) }
        divider.proportion = 0.3f
        palettes.select(2)
        palettes.select(1)
        assertEquals(0.3f, palettes.state.tab(1)!!.root!!.share)
        assertEquals(0.5f, palettes.state.tab(2)!!.root!!.share)
        assertEquals(0.3f, divider.proportion)
    }

    fun `test other changes don't rebuild a tab`() {
        start(listOf("(Project | Gradle)"))
        val cell = cellShowing("Project")
        manager.hideToolWindow("Gradle", false)
        palettes.moveIn("Terminal")
        assertNotSame("this one does", cell, cellShowing("Project"))

        val now = cellShowing("Project")
        palettes.addTab(1)
        palettes.select(1)
        manager.getToolWindow("Gradle")!!.show()
        flush()
        assertSame(now, cellShowing("Project"))
    }

    fun `test sizes in a palette don't change those in the main window`() {
        val layout = manager.getLayout()
        layout.setUnifiedAnchorWeight(ToolWindowAnchor.LEFT, 0.25f)
        layout.getInfo("Terminal")!!.weight = 0.2f
        start(listOf("(Terminal | Gradle)"))
        // The IDE measures a tool window when it changes size.
        for (id in listOf("Terminal", "Gradle")) {
            project.messageBus.syncPublisher(ToolWindowManagerListener.TOPIC).stateChanged(manager, manager.getToolWindow(id)!!, ToolWindowManagerEventType.MovedOrResized)
        }
        flush()

        assertEquals(0.25f, manager.getLayout().getUnifiedAnchorWeight(ToolWindowAnchor.LEFT))
        palettes.close(1)
        assertEquals(0.2f, manager.getLayout().getInfo("Terminal")!!.weight)
    }

    /** With the order as a rank. The IDE renumbers the buttons it makes room between. */
    private fun homes(): List<Home> {
        val ranks = HashMap<Side, Int>()
        return ToolWindows(manager).places().values.map { it.home }.sortedWith(compareBy({ it.side }, { it.order }))
            .map { it.copy(order = ranks.merge(it.side, 1, Int::plus)!!, weight = 0f) }
    }
}
