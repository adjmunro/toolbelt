package dev.toolbelt.panel

import com.intellij.openapi.Disposable
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.RegisterToolWindowTask
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowAnchor
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.WINDOW_INFO_DEFAULT_TOOL_WINDOW_PANE_ID
import com.intellij.openapi.wm.impl.DesktopLayout
import com.intellij.openapi.wm.impl.ToolWindowManagerImpl
import com.intellij.openapi.wm.safeToolWindowPaneId
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.testFramework.replaceService
import com.intellij.toolWindow.ToolWindowPane
import dev.toolbelt.core.ToolbeltSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import java.awt.Rectangle
import javax.swing.JComponent
import javax.swing.JFrame
import javax.swing.JPanel

/**
 * The IDE's real tool window manager, with real panes and buttons. Tests normally get a stub that has no layout at all.
 * Only the window is ours, because the IDE makes none in tests. The frames are never shown.
 */
abstract class PanelTestCase : BasePlatformTestCase() {
    internal lateinit var manager: ToolWindowManagerImpl
    internal val panel get() = ControlPanel.getInstance(project)
    internal val windows = mutableListOf<FakeWindow>()
    internal val tabNames get() = panel.state.tabs.map { it.name }

    private lateinit var scope: CoroutineScope

    override fun setUp() {
        super.setUp()
        scope = CoroutineScope(SupervisorJob())
        project.replaceService(ToolWindowManager::class.java, ToolWindowManagerImpl(project, scope), testRootDisposable)
        manager = ToolWindowManager.getInstance(project) as ToolWindowManagerImpl
        manager.layoutState = DesktopLayout()
        addPane(WINDOW_INFO_DEFAULT_TOOL_WINDOW_PANE_ID, JPanel(), testRootDisposable)
        panel.opener = PanelWindow.Opener { _, strip, bounds, focus, onClose, onGone ->
            FakeWindow(strip, bounds, focus, onClose, onGone).also { windows += it }
        }
        register("Project", ToolWindowAnchor.LEFT)
        register("Structure", ToolWindowAnchor.LEFT, split = true)
        register("Terminal", ToolWindowAnchor.BOTTOM)
        register("Problems", ToolWindowAnchor.BOTTOM)
        register("Gradle", ToolWindowAnchor.RIGHT)
        flush()
    }

    override fun tearDown() {
        try {
            ToolbeltSettings.getInstance().setEnabled(PanelFeature.id, true)
            panel.close()
            panel.opener = DockPanelWindow
            flush()
            PanelStore.getInstance(project).loadState(PanelState())
            LastPanel.getInstance().loadState(LastPanel.Data())
            manager.layoutToRestoreLater = null
            manager.layoutState = DesktopLayout()
            scope.cancel()
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    protected fun register(id: String, anchor: ToolWindowAnchor, split: Boolean = false, available: Boolean = true): ToolWindow =
        manager.registerToolWindow(RegisterToolWindowTask(id, anchor, JPanel(), split, shouldBeAvailable = available))

    /** What the panel does in answer to the IDE happens a moment later. */
    protected fun flush() = PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

    /** Where the user would see it, such as "panel LEFT", "main BOTTOM split hidden" or "main RIGHT hidden, no button". */
    protected fun where(id: String): String {
        val info = manager.getLayout().getInfo(id) ?: return "nowhere"
        val toolWindow = manager.getToolWindow(id)
        val pane = when (val pane = info.safeToolWindowPaneId) {
            PANEL_PANE -> "panel"
            WINDOW_INFO_DEFAULT_TOOL_WINDOW_PANE_ID -> "main"
            else -> pane
        }
        val hasButton = if (toolWindow == null) info.isShowStripeButton else manager.isStripeButtonShow(toolWindow)
        return "$pane ${info.anchor.side}" + (if (info.isSplit) " split" else "") +
            (if (toolWindow?.isVisible != true) " hidden" else "") + (if (!hasButton) ", no button" else "")
    }

    protected fun assertWhere(vararg expected: Pair<String, String>) =
        assertEquals(expected.toMap(), expected.associate { (id, _) -> id to where(id) })

    protected fun show(id: String) {
        manager.getToolWindow(id)!!.show()
        flush()
    }

    /** What the IDE calls when a button or header is dropped. */
    protected fun drop(id: String, pane: String, anchor: ToolWindowAnchor, split: Boolean = false) {
        manager.javaClass.methods.single { it.name.startsWith("setSideToolAndAnchor") }.invoke(manager, id, pane, anchor, -1, split)
        flush()
    }

    protected fun toggle(on: Boolean) {
        ToolbeltSettings.getInstance().setEnabled(PanelFeature.id, on)
        flush()
    }

    private fun addPane(id: String, centre: JComponent, parent: Disposable) {
        val pane = ToolWindowPane.create(JFrame(), id)
        pane.setDocumentComponent(centre)
        manager.javaClass.methods.single { it.name.startsWith("addToolWindowPane") }.invoke(manager, pane, parent)
    }

    internal inner class FakeWindow(
        val strip: JComponent, val startBounds: Rectangle?, val focused: Boolean, private val onClose: () -> Unit, private val onGone: () -> Unit,
    ) : PanelWindow {
        private val life = Disposer.newDisposable()
        override val centre = PanelCentre()
        override var isActive = false
        override var bounds: Rectangle? = Rectangle(10, 20, 300, 400)
        var isOpen = true
        var broughtToFront = 0

        init {
            addPane(PANEL_PANE, centre, life)
        }

        override fun toFront() {
            broughtToFront++
        }

        /** In the order of the real one: our own clean-up, then the IDE's, which strips whatever is left in the pane. */
        override fun close() {
            if (!isOpen) return
            isOpen = false
            onClose()
            vanish()
        }

        /** What the IDE does when it closes the project, without asking us first. */
        fun vanish() {
            isOpen = false
            Disposer.dispose(life)
            onGone()
        }
    }
}
