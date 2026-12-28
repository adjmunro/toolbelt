package nz.adjmunro.toolbelt.zen

import com.intellij.configurationStore.runInAllowSaveMode
import com.intellij.ide.plugins.IdeaPluginDescriptorImpl
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.ide.ui.UISettings
import com.intellij.ide.ui.UISettingsListener
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowAnchor.BOTTOM
import com.intellij.openapi.wm.ToolWindowAnchor.LEFT
import com.intellij.openapi.wm.ToolWindowAnchor.RIGHT
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.ToolWindowType
import com.intellij.openapi.wm.ex.ToolWindowManagerListener
import com.intellij.testFramework.EditorTestUtil
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.TestActionEvent
import java.nio.file.Files
import javax.swing.SwingConstants
import nz.adjmunro.toolbelt.core.FeatureBean
import nz.adjmunro.toolbelt.core.ToolbeltSettings

/** Getting in and out, whatever happens in between. */
class ZenModeTest : ZenTestCase() {
    fun `test the feature is registered and on by default`() {
        assertTrue(FeatureBean.EP_NAME.extensionList.any { it.id == ZenFeature.id })
        assertTrue(ZenFeature.isEnabled)
        assertFalse("but zen mode itself is off", zen.isOn)
    }

    fun `test only the editors and their tabs are left, and leaving puts everything back`() {
        toolWindow("Project", LEFT)
        toolWindow("Structure", LEFT, split = true)
        toolWindow("Terminal", BOTTOM)
        toolWindow("Gradle", RIGHT, visible = false)
        val before = bars

        enter()
        assertEmpty(visible())
        assertEquals(everythingHidden, bars)

        leave()
        assertEquals(setOf("Project", "Structure", "Terminal"), visible())
        assertEquals(before, bars)
    }

    fun `test what was hidden before stays hidden after`() {
        val before = bars.copy(navigationBar = false, statusBar = false)
        setBars(before)

        enter()
        leave()

        assertEquals(before, bars)
    }

    fun `test a tool window outside the main window is left alone`() {
        toolWindow("Project", LEFT)
        toolWindow("Own window", RIGHT, visible = false).apply {
            setType(ToolWindowType.WINDOWED, null)
            show()
        }
        toolWindow("In the panel", BOTTOM)
        manager.getLayout().getInfo("In the panel")!!.toolWindowPaneId = "some other window"

        enter()
        assertEquals(setOf("In the panel", "Own window"), visible())

        showOrHide()
        settle()
        showOrHide()
        settle()
        assertEquals(setOf("In the panel", "Own window"), visible())
    }

    fun `test the record is on disk before anything is hidden`() {
        toolWindow("Project", LEFT)
        val before = bars
        val found = mutableListOf<Bars?>()
        ApplicationManager.getApplication().messageBus.connect(testRootDisposable)
            .subscribe(UISettingsListener.TOPIC, UISettingsListener { found += ZenFile.read() })
        project.messageBus.connect(testRootDisposable).subscribe(ToolWindowManagerListener.TOPIC, object : ToolWindowManagerListener {
            override fun stateChanged(toolWindowManager: ToolWindowManager) {
                found += ZenFile.read()
            }
        })

        enter()

        assertTrue(found.isNotEmpty())
        assertTrue("$found", found.all { it == before })
    }

    fun `test after a crash zen mode is still on, and leaving still puts everything back`() {
        toolWindow("Project", LEFT)
        // No two neighbours alike, so none can be mixed up.
        val before = Bars(toolbar = true, navigationBar = false, statusBar = true, buttonStrips = false, tabs = SwingConstants.LEFT)
        setBars(before)
        settings.change { it.copy(hideTabs = true) }
        enter()

        killAndRestart()
        assertTrue(zen.isOn)
        assertEmpty(visible())
        assertEquals(everythingHidden.copy(tabs = UISettings.TABS_NONE), bars)
        killAndRestart()

        leave()
        assertEquals(before, bars)
        assertEquals(setOf("Project"), visible())
    }

    fun `test a crash before the hidden settings were saved leaves zen mode on too`() {
        val before = bars
        enter()
        setBars(before)

        killAndRestart()
        assertEquals(everythingHidden, bars)

        leave()
        assertEquals(before, bars)
    }

    fun `test entering again changes nothing`() {
        val before = bars
        enter()
        enter()
        zen.set(false)
        zen.set(true)
        zen.set(true)
        waitFor("zen mode to start again") { zen.isOn }
        settle()
        assertEquals(everythingHidden, bars)

        leave()
        assertEquals(before, bars)
    }

    fun `test clicking again while the record is being written`() {
        val before = bars
        enterHalfway()

        zen.set(false)
        zen.set(true)
        waitFor("zen mode to start") { zen.isOn }
        giveItTime()

        leave()
        assertEquals(before, bars)
    }

    fun `test changing your mind straight away hides nothing`() {
        toolWindow("Project", LEFT)
        val before = bars

        zen.set(true)
        leave()

        assertEquals(before, bars)
        assertEquals(setOf("Project"), visible())
        killAndRestart()
        assertFalse(zen.isOn)
    }

    fun `test switching the feature off leaves zen mode at once`() {
        toolWindow("Project", LEFT)
        val before = bars
        enter()

        ToolbeltSettings.getInstance().setEnabled(ZenFeature.id, false)
        assertEquals(before, bars)
        assertEquals(setOf("Project"), visible())
        assertFalse(zen.isOn)
        waitFor("the record to go") { !Files.exists(ZenFile.path) }

        ToolbeltSettings.getInstance().setEnabled(ZenFeature.id, true)
        settle()
        assertFalse("switching it on again doesn't start zen mode", zen.isOn)
        enter()
        assertEquals(everythingHidden, bars)
    }

    fun `test a crash with the feature switched off puts everything back at startup`() {
        toolWindow("Project", LEFT)
        val before = bars
        enter()
        ToolbeltSettings.getInstance().loadState(ToolbeltSettings.Data(setOf(ZenFeature.id)))

        killAndRestart()

        assertFalse(zen.isOn)
        assertEquals(before, bars)
        assertEquals(setOf("Project"), visible())
        waitFor("the record to go") { !Files.exists(ZenFile.path) }
    }

    fun `test removing the plugin puts everything back`() {
        toolWindow("Project", LEFT)
        val before = bars
        enter()
        // Not through the message bus. The index would hear of it too, and wait for a new set of plugins for ever.
        val listener = ZenUnloadListener()

        listener.beforePluginUnload(PluginManagerCore.getPlugin(PluginManagerCore.CORE_ID)!!, false)
        assertTrue("another plugin is none of our business", zen.isOn)
        listener.beforePluginUnload(PluginManagerCore.getPlugin(PluginId.getId("nz.adjmunro.toolbelt"))!!, false)

        assertEquals(before, bars)
        assertEquals(setOf("Project"), visible())
        assertFalse("nobody is left to tidy up later", Files.exists(ZenFile.path))
    }

    fun `test removing the plugin with a restart puts everything back`() {
        toolWindow("Project", LEFT)
        val before = bars
        enter()
        val plugin = PluginManagerCore.getPlugin(PluginId.getId("nz.adjmunro.toolbelt")) as IdeaPluginDescriptorImpl
        val listener = ZenExitListener()

        listener.appClosing()
        assertTrue("an ordinary restart comes back in zen mode", zen.isOn)
        plugin.isDeleted = true
        try {
            listener.appClosing()
        } finally {
            plugin.isDeleted = false
        }

        assertEquals(before, bars)
        assertEquals(setOf("Project"), visible())
        assertFalse(Files.exists(ZenFile.path))
    }

    fun `test a project that was closed when zen mode ended gets its tool windows back`() {
        val project = toolWindow("Project", LEFT)
        toolWindow("Terminal", BOTTOM)
        enter()
        val saved = this.project.getService(ZenToolWindows::class.java).state
        leave()
        listOf(project, manager.getToolWindow("Terminal")!!).forEach(ToolWindow::hide)

        this.project.getService(ZenToolWindows::class.java).loadState(saved)
        projectOpens()

        assertEquals(setOf("Project", "Terminal"), visible())
    }

    fun `test a project that opens in zen mode has its tool windows hidden`() {
        enter()
        zen.toggleRevealed()
        settle()
        toolWindow("Project", LEFT)
        zen.toggleRevealed()

        // Before the change that toggleRevealed has asked for.
        project.getService(ZenToolWindows::class.java).projectOpened()
        assertEmpty(visible())

        leave()
        assertEquals(setOf("Project"), visible())
    }

    fun `test calling it off while the record is being written hides nothing`() {
        toolWindow("Project", LEFT)
        val before = bars
        enterHalfway()

        leave()
        giveItTime()

        assertFalse(zen.isOn)
        assertEquals(before, bars)
        assertEquals(setOf("Project"), visible())
    }

    fun `test the IDE is told to redraw its bars, once each way`() {
        val seen = mutableListOf<Boolean>()
        ApplicationManager.getApplication().messageBus.connect(testRootDisposable)
            .subscribe(UISettingsListener.TOPIC, UISettingsListener { seen += it.showNavigationBar })

        enter()
        assertEquals(listOf(false), seen)
        leave()
        assertEquals(listOf(false, true), seen)
    }

    fun `test what you change in zen mode stays, also after a crash`() {
        setBars(bars.copy(statusBar = false))
        enter()

        userChanges {
            showStatusBar = true
            editorTabPlacement = SwingConstants.LEFT
        }
        killAndRestart()
        assertEquals(SwingConstants.LEFT, bars.tabs)
        leave()

        assertEquals(Bars(toolbar = true, navigationBar = true, statusBar = true, buttonStrips = true, tabs = SwingConstants.LEFT), bars)
    }

    fun `test a bar you turn off while everything is showing stays off`() {
        settings.change { it.copy(revealBars = true) }
        enter()
        zen.toggleRevealed()
        settle()

        userChanges {
            showStatusBar = false
            hideToolStripes = true
        }
        zen.toggleRevealed()
        settle()
        zen.toggleRevealed()
        settle()
        assertFalse(bars.statusBar)

        // And back, twice, without an update of our own in between.
        userChanges { showNavigationBar = false }
        userChanges { showNavigationBar = true }

        leave()
        assertEquals(Bars(toolbar = true, navigationBar = true, statusBar = false, buttonStrips = false, tabs = SwingConstants.TOP), bars)
    }

    fun `test distraction free mode ends zen mode before it saves anything`() {
        toolWindow("Project", LEFT)
        val before = bars
        enter()
        try {
            toggleDistractionFreeMode()
            assertFalse(zen.isOn)
        } finally {
            toggleDistractionFreeMode()
        }

        assertEquals(before, bars)
    }

    fun `test distraction free mode that ends in zen mode`() {
        // It has a toolbar setting of its own, and doesn't touch this one.
        val before = bars
        toggleDistractionFreeMode()
        try {
            enter()
        } finally {
            toggleDistractionFreeMode()
        }
        killAndRestart()
        leave()

        assertEquals(before, bars)
    }

    private fun toggleDistractionFreeMode() {
        val action = ActionManager.getInstance().getAction("ToggleDistractionFreeMode")
        action.actionPerformed(TestActionEvent.createTestEvent(action, SimpleDataContext.getProjectContext(project)))
        settle()
    }

    fun `test a change still being written down as zen mode ends leaves no record`() {
        enter()
        synchronized(ZenFile) {
            // As when writing down a change is slow: it has the lock, and has seen zen mode on.
            zen.set(false)
            giveItTime()
            ZenFile.write(bars)
        }

        waitFor("the record to go") { !Files.exists(ZenFile.path) }
    }

    fun `test a write that was held up until zen mode was called off leaves no record`() {
        synchronized(ZenFile) {
            // Waiting for the lock that we have.
            zen.set(true)
            giveItTime()
            // Gone for good, so nobody would be left to delete what is written after.
            unloadPlugin()
        }
        giveItTime()

        assertFalse(Files.exists(ZenFile.path))
        assertFalse(zen.isOn)
    }

    fun `test zen mode can start after a failure to write the record`() {
        val inTheWay = ZenFile.path.resolve("in the way")
        Files.createDirectories(inTheWay)
        var failed = false
        try {
            withErrorsLogged({ failed = true }) {
                zen.set(true)
                waitFor("the write to fail") { failed }
                giveItTime()
            }
        } finally {
            Files.delete(inTheWay)
            Files.delete(ZenFile.path)
        }
        assertFalse(zen.isOn)

        enter()
        assertEquals(everythingHidden, bars)
    }

    fun `test a record that can't be read counts as everything showing`() {
        val before = bars
        enter()
        Files.write(ZenFile.path, byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x80.toByte()))

        killAndRestart()
        assertTrue(zen.isOn)
        leave()

        assertEquals(before, bars)
    }

    private fun withErrorsLogged(onError: () -> Unit, action: () -> Unit) =
        LoggedErrorProcessor.executeWith<Throwable>(object : LoggedErrorProcessor() {
            override fun processError(category: String, message: String, details: Array<out String>, t: Throwable?): Set<Action> {
                onError()
                return Action.NONE
            }
        }) { action() }

    fun `test the plugin going while zen mode is being switched leaves no record`() {
        val before = bars
        enter()
        zen.set(false)
        unloadPlugin()
        assertFalse("on the way out", Files.exists(ZenFile.path))
        giveItTime()

        enterHalfway()
        unloadPlugin()
        assertFalse("on the way in", Files.exists(ZenFile.path))
        giveItTime()
        assertFalse(Files.exists(ZenFile.path))
        assertFalse(zen.isOn)
        assertEquals(before, bars)
    }

    fun `test the plugin going before any project has opened puts the bars back`() {
        val before = bars
        enter()

        killAndRestartAtOnce()
        unloadPlugin()
        assertEquals(before, bars)
        assertFalse(Files.exists(ZenFile.path))

        awaitResumed()
        settle()
        assertFalse(zen.isOn)
        assertEquals(before, bars)
    }

    fun `test the plugin switched off with a restart puts everything back`() {
        val before = bars
        enter()
        val id = PluginId.getId("nz.adjmunro.toolbelt")
        PluginManagerCore.disablePlugin(id)
        try {
            ZenExitListener().appClosing()
        } finally {
            PluginManagerCore.enablePlugin(id)
        }

        assertEquals(before, bars)
        assertFalse(Files.exists(ZenFile.path))
    }

    fun `test the listeners for the plugin going are registered`() {
        val declared = (PluginManagerCore.getPlugin(PluginId.getId("nz.adjmunro.toolbelt")) as IdeaPluginDescriptorImpl)
            .appContainerDescriptor.listeners.map { it.listenerClassName }

        assertContainsElements(declared, ZenUnloadListener::class.java.name, ZenExitListener::class.java.name)
    }

    private fun unloadPlugin() =
        ZenUnloadListener().beforePluginUnload(PluginManagerCore.getPlugin(PluginId.getId("nz.adjmunro.toolbelt"))!!, false)

    fun `test the settings are on disk before the record goes`() {
        runInAllowSaveMode(true) {
            enter()
            ApplicationManager.getApplication().saveSettings()
            assertTrue("HIDE_TOOL_STRIPES" in savedSettings())
            leave()
            assertFalse("HIDE_TOOL_STRIPES" in savedSettings())

            enter()
            ApplicationManager.getApplication().saveSettings()
            assertTrue("HIDE_TOOL_STRIPES" in savedSettings())
            unloadPlugin()
            assertFalse("HIDE_TOOL_STRIPES" in savedSettings())
        }
    }

    private fun savedSettings(): String =
        PathManager.getConfigDir().resolve("options/ui.lnf.xml").let { if (Files.exists(it)) Files.readString(it) else "" }

    fun `test a tool window that isn't there yet when zen mode ends comes back when it is`() {
        val commit = toolWindow("Commit", LEFT)
        toolWindow("Gradle", RIGHT)
        enter()
        // As while a project opens.
        commit.isAvailable = false
        @Suppress("DEPRECATION")
        manager.unregisterToolWindow("Gradle")
        leave()

        commit.isAvailable = true
        settle()
        assertEquals(setOf("Commit"), visible())
        toolWindow("Gradle", RIGHT, visible = false)
        assertTrue("registered as showing", manager.getLayout().getInfo("Gradle")!!.isVisible)
    }

    fun `test an undocked tool window`() {
        toolWindow("Project", LEFT, visible = false).apply {
            setType(ToolWindowType.SLIDING, null)
            show()
        }
        enter()
        assertEmpty(visible())
        leave()
        assertEquals(setOf("Project"), visible())
    }

    fun `test one that lost its place for good doesn't turn up later`() {
        toolWindow("Project", LEFT)
        toolWindow("Commit", LEFT, visible = false)
        enter()
        manager.getToolWindow("Commit")!!.activate(null)
        settle()
        leave()

        manager.getToolWindow("Commit")!!.hide()
        projectOpens()
        assertEmpty(visible())
    }

    fun `test an editor that gets its width back shows the start of the line again`() {
        myFixture.configureByText("a.txt", "x".repeat(300))
        val editor = myFixture.editor
        val toolWindows = project.getService(ZenToolWindows::class.java)
        fun offsetAfter(caret: Int, oldWidth: Int): Int {
            editor.caretModel.moveToOffset(caret)
            editor.scrollingModel.scrollHorizontally(50)
            toolWindows.scrollBack(editor, oldWidth)
            return editor.scrollingModel.horizontalScrollOffset
        }
        EditorTestUtil.setEditorVisibleSize(editor, 100, 10)
        val width = editor.scrollingModel.visibleArea.width

        assertEquals(0, offsetAfter(caret = 20, oldWidth = width / 2))
        assertEquals("not if that hides the caret", 50, offsetAfter(caret = 250, oldWidth = width / 2))
        assertEquals("not if it is no wider", 50, offsetAfter(caret = 20, oldWidth = width))
    }

    fun `test a bar you bring back yourself stays`() {
        setBars(bars.copy(statusBar = false))
        enter()
        UISettings.getInstance().showStatusBar = true
        UISettings.getInstance().fireUISettingsChanged()

        showOrHide()
        settle()
        showOrHide()
        settle()
        assertTrue(bars.statusBar)

        leave()
        assertTrue(bars.statusBar)
    }

    fun `test tabs you move yourself stay there`() {
        settings.change { it.copy(hideTabs = true) }
        enter()
        UISettings.getInstance().editorTabPlacement = SwingConstants.LEFT

        showOrHide()
        settle()
        leave()

        assertEquals(SwingConstants.LEFT, bars.tabs)
    }

    fun `test the settings for tabs and bars apply at once`() {
        enter()
        settings.change { it.copy(hideTabs = true) }
        assertEquals(UISettings.TABS_NONE, bars.tabs)
        showOrHide()
        settle()
        assertEquals("only the button strips so far", everythingHidden.copy(buttonStrips = true, tabs = UISettings.TABS_NONE), bars)

        settings.change { it.copy(revealBars = true) }
        assertEquals(Bars(toolbar = true, navigationBar = true, statusBar = true, buttonStrips = true, tabs = UISettings.TABS_NONE), bars)
        showOrHide()
        settle()
        assertEquals(everythingHidden.copy(tabs = UISettings.TABS_NONE), bars)

        settings.change { it.copy(hideTabs = false) }
        assertEquals(SwingConstants.TOP, bars.tabs)
    }
}
