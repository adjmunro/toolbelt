package nz.adjmunro.toolbelt.palette

import com.intellij.ide.IdeEventQueue
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectCloseListener
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.RegisterToolWindowTask
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowAnchor
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.WINDOW_INFO_DEFAULT_TOOL_WINDOW_PANE_ID
import com.intellij.openapi.wm.impl.DesktopLayout
import com.intellij.openapi.wm.impl.IdeGlassPaneImpl
import com.intellij.openapi.wm.impl.ToolWindowManagerImpl
import com.intellij.openapi.wm.safeToolWindowPaneId
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.testFramework.replaceService
import com.intellij.toolWindow.ToolWindowPane
import nz.adjmunro.toolbelt.core.ToolbeltSettings
import nz.adjmunro.toolbelt.core.testing.settleProjectSystem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import java.awt.BorderLayout
import java.awt.Container
import java.awt.Dimension
import java.awt.Point
import java.awt.Rectangle
import java.awt.event.ComponentEvent
import javax.swing.Box
import javax.swing.JComponent
import javax.swing.JFrame
import javax.swing.JPanel

/**
 * The IDE's real tool window manager, with real panes and buttons. Tests normally get a stub that has no layout at all.
 * Only the windows are ours. They hold what the real ones do, but never reach the screen.
 */
abstract class PaletteTestCase : BasePlatformTestCase() {
    internal lateinit var manager: ToolWindowManagerImpl
    internal val palettes get() = Palettes.getInstance(project)
    internal val windows = mutableListOf<FakeWindow>()
    internal lateinit var main: MainFrame

    /** As in [text]. */
    protected val shown get() = palettes.state.text()

    private lateinit var scope: CoroutineScope

    override fun setUp() {
        super.setUp()
        settleProjectSystem(project)
        scope = CoroutineScope(SupervisorJob())
        project.replaceService(ToolWindowManager::class.java, ToolWindowManagerImpl(project, scope), testRootDisposable)
        manager = ToolWindowManager.getInstance(project) as ToolWindowManagerImpl
        manager.layoutState = DesktopLayout()
        main = MainFrame()
        PlatformInternals.addPane(manager, main.pane, testRootDisposable)
        palettes.dragging.mainFrame = { main.takeIf { it.isOpen } }
        palettes.factory = PaletteWindow.Factory { _, onClosing -> FakeWindow(onClosing).also { windows += it } }
        palettes.dragging.systemPointer = { null }
        palettes.dragging.makeLabel = { null }
        register("Project", ToolWindowAnchor.LEFT)
        register("Structure", ToolWindowAnchor.LEFT, split = true)
        register("Terminal", ToolWindowAnchor.BOTTOM)
        register("Problems", ToolWindowAnchor.BOTTOM)
        register("Gradle", ToolWindowAnchor.RIGHT)
        flush()
    }

    override fun tearDown() {
        try {
            // Off and on also forgets that this IDE can't open any.
            toggle(false)
            toggle(true)
            for (palette in palettes.state.open) palettes.close(palette.id)
            palettes.factory = FramePaletteWindow
            palettes.dragging.systemPointer = Pointer::ofSystem
            palettes.dragging.makeLabel = ::DragLabel
            palettes.dragging.mainFrame = { null }
            flush()
            PaletteStore.getInstance(project).loadState(PaletteState())
            LastPalettes.getInstance().loadState(LastPalettes.Data())
            palettes.forget()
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

    /** What the palettes do in answer to the IDE happens a moment later. */
    protected fun flush() = PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

    /** Starts with these palettes open, as in [palettes]. */
    internal fun start(vararg tabs: List<String>) {
        PaletteStore.getInstance(project).loadState(palettes(*tabs))
        palettes.restore()
        flush()
    }

    /** Where the user would see it, such as "palette", "main BOTTOM split hidden" or "main RIGHT hidden, no button". */
    protected fun where(id: String): String {
        val info = manager.getLayout().getInfo(id) ?: return "nowhere"
        val toolWindow = manager.getToolWindow(id)
        val hidden = if (toolWindow?.isVisible != true) " hidden" else ""
        val place = Place(Home(id, info.safeToolWindowPaneId), visible = true)
        if (place.inPalette) return "palette$hidden"
        val button = if (toolWindow == null) info.isShowStripeButton else manager.isStripeButtonShow(toolWindow)
        val pane = if (info.safeToolWindowPaneId == WINDOW_INFO_DEFAULT_TOOL_WINDOW_PANE_ID) "main" else info.safeToolWindowPaneId
        return "$pane ${info.anchor.toString().uppercase()}" + (if (info.isSplit) " split" else "") + hidden + (if (button) "" else ", no button")
    }

    protected fun assertWhere(vararg expected: Pair<String, String>) =
        assertEquals(expected.toMap(), expected.associate { (id, _) -> id to where(id) })

    /** The cell that shows a tool window, found the way the user would: by looking. */
    internal fun cellShowing(id: String): PaletteView.Cell? = windows.filter { it.isOpen }.firstNotNullOfOrNull { window ->
        (window.content as PaletteView).front?.cells?.get(id)?.takeIf { it.isVisible && it.isHere }
    }

    protected fun toggle(on: Boolean) {
        ToolbeltSettings.getInstance().setEnabled(PaletteFeature.id, on)
        flush()
    }

    internal fun layout(container: Container) {
        container.doLayout()
        container.components.filterIsInstance<Container>().forEach(::layout)
    }

    /** The main window, at 0,0 and as large as [width] by [height], with a toolbar, a status bar and the strips of buttons. */
    internal class MainFrame : JFrame() {
        val pane: ToolWindowPane = ToolWindowPane.create(this, WINDOW_INFO_DEFAULT_TOOL_WINDOW_PANE_ID)
        val strips = JPanel(BorderLayout())

        /** Most tests are about other windows, and this one would only be in their way. */
        var isOpen = false

        init {
            pane.setDocumentComponent(JPanel())
            strips.add(pane)
            for (side in listOf(BorderLayout.WEST, BorderLayout.EAST)) strips.add(Box.createRigidArea(Dimension(40, 0)), side)
            contentPane.add(Box.createRigidArea(Dimension(0, 40)), BorderLayout.NORTH)
            contentPane.add(strips)
            contentPane.add(Box.createRigidArea(Dimension(0, 30)), BorderLayout.SOUTH)
            glassPane = IdeGlassPaneImpl(rootPane)
            setBounds(0, 0, 1000, 870)
            rootPane.setBounds(0, 0, width, height)
        }

        override fun isShowing() = isOpen
        override fun getLocationOnScreen(): Point = location
    }

    internal inner class FakeWindow(private val onClosing: () -> Unit) : PaletteWindow {
        private val life = Disposer.newDisposable()
        var isOpen = true
        var active = false
        var minimized = false
        var focused = false
        var startBounds: Rectangle? = null
        lateinit var content: JComponent

        override val frame = object : JFrame() {
            override fun isShowing() = isOpen
            override fun isActive() = active

            // As Java does for a window on the screen.
            override fun setLocation(x: Int, y: Int) {
                super.setLocation(x, y)
                IdeEventQueue.getInstance().dispatchEvent(ComponentEvent(this, ComponentEvent.COMPONENT_MOVED))
            }
            override fun getExtendedState() = if (minimized) ICONIFIED else NORMAL
            override fun getLocationOnScreen(): Point = location
        }

        /** Swing only does this for windows on the screen. */
        fun layout() {
            frame.rootPane.setBounds(0, 0, frame.width, frame.height)
            layout(frame.rootPane)
        }

        override fun show(content: JComponent, strip: TabStrip, bounds: Rectangle?, focus: Boolean) {
            this.content = content
            startBounds = bounds
            focused = focus
            frame.bounds = bounds ?: Rectangle(1000, 100, 600, 436)
            frame.contentPane.add(content)
        }

        /** The red button, or the IDE when the project closes. */
        override fun close() {
            if (!isOpen) return
            isOpen = false
            onClosing()
            Disposer.dispose(life)
        }
    }
}

/** What the IDE announces before it saves a project for the last time. */
internal fun Project.aboutToSaveAndClose() =
    ApplicationManager.getApplication().messageBus.syncPublisher(ProjectCloseListener.TOPIC).projectClosingBeforeSave(this)
