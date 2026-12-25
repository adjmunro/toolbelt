package dev.toolbelt.zen

import com.intellij.ide.plugins.IdeaPluginDescriptorImpl
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.ide.ui.UISettings
import com.intellij.ide.ui.UISettingsListener
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowAnchor.BOTTOM
import com.intellij.openapi.wm.ToolWindowAnchor.LEFT
import com.intellij.openapi.wm.ToolWindowAnchor.RIGHT
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.ToolWindowType
import com.intellij.openapi.wm.ex.ToolWindowManagerListener
import com.intellij.util.ui.UIUtil
import dev.toolbelt.core.FeatureBean
import dev.toolbelt.core.ToolbeltSettings
import java.nio.file.Files
import javax.swing.SwingConstants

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

    fun `test sizes don't creep, but a divider you move stays where you put it`() {
        toolWindow("Project", LEFT)
        toolWindow("Terminal", BOTTOM)
        val layout = { id: String -> manager.getLayout().getInfo(id)!! }
        layout("Project").sideWeight = 0.5267f
        layout("Terminal").weight = 0.33f
        enter()
        doubleEscape()
        settle()

        // The first is what the IDE's rounding does in a window of another height.
        layout("Project").sideWeight = 0.5284f
        layout("Terminal").weight = 0.45f
        killAndRestart()
        leave()

        assertEquals(0.5267f, layout("Project").sideWeight)
        assertEquals(0.45f, layout("Terminal").weight)
        assertEquals(setOf("Project", "Terminal"), visible())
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

        doubleEscape()
        settle()
        doubleEscape()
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
        val before = bars
        enter()

        killAndRestart()
        assertTrue(zen.isOn)
        assertEmpty(visible())
        assertEquals(everythingHidden, bars)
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
        zen.set(true)
        while (!Files.exists(ZenFile.path)) {
            UIUtil.dispatchAllInvocationEvents()
            Thread.sleep(1)
        }
        assertFalse(zen.isOn)

        zen.set(false)
        zen.set(true)
        waitFor("zen mode to start") { zen.isOn }
        // Long enough for the second request to be dealt with too.
        repeat(50) {
            settle()
            Thread.sleep(2)
        }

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
        val listener = ZenMode.UnloadListener(zen)

        listener.beforePluginUnload(PluginManagerCore.getPlugin(PluginManagerCore.CORE_ID)!!, false)
        assertTrue("another plugin is none of our business", zen.isOn)
        listener.beforePluginUnload(PluginManagerCore.getPlugin(PluginId.getId("dev.toolbelt.ide"))!!, false)

        assertEquals(before, bars)
        assertEquals(setOf("Project"), visible())
        assertFalse("nobody is left to tidy up later", Files.exists(ZenFile.path))
    }

    fun `test removing the plugin with a restart puts everything back`() {
        toolWindow("Project", LEFT)
        val before = bars
        enter()
        val plugin = PluginManagerCore.getPlugin(PluginId.getId("dev.toolbelt.ide")) as IdeaPluginDescriptorImpl
        val listener = ZenMode.ExitListener(zen)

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

        projectOpens()
        assertEmpty(visible())

        leave()
        assertEquals(setOf("Project"), visible())
    }

    fun `test a bar you bring back yourself stays`() {
        setBars(bars.copy(statusBar = false))
        enter()
        UISettings.getInstance().showStatusBar = true
        UISettings.getInstance().fireUISettingsChanged()

        doubleEscape()
        settle()
        doubleEscape()
        settle()
        assertTrue(bars.statusBar)

        leave()
        assertTrue(bars.statusBar)
    }

    fun `test tabs you move yourself stay there`() {
        settings.change { it.copy(hideTabs = true) }
        enter()
        UISettings.getInstance().editorTabPlacement = SwingConstants.LEFT

        doubleEscape()
        settle()
        leave()

        assertEquals(SwingConstants.LEFT, bars.tabs)
    }

    fun `test the settings for tabs and bars apply at once`() {
        enter()
        settings.change { it.copy(hideTabs = true) }
        assertEquals(UISettings.TABS_NONE, bars.tabs)
        doubleEscape()
        settle()
        assertEquals("only the button strips so far", everythingHidden.copy(buttonStrips = true, tabs = UISettings.TABS_NONE), bars)

        settings.change { it.copy(revealBars = true) }
        assertEquals(Bars(toolbar = true, navigationBar = true, statusBar = true, buttonStrips = true, tabs = UISettings.TABS_NONE), bars)
        doubleEscape()
        settle()
        assertEquals(everythingHidden.copy(tabs = UISettings.TABS_NONE), bars)

        settings.change { it.copy(hideTabs = false) }
        assertEquals(SwingConstants.TOP, bars.tabs)
    }
}
