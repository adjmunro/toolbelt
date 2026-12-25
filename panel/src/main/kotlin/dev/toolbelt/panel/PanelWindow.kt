package dev.toolbelt.panel

import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.NullableComponent
import com.intellij.openapi.ui.ThreeComponentsSplitter
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.WindowStateService
import com.intellij.openapi.wm.IdeFrame
import com.intellij.ui.ComponentUtil
import com.intellij.ui.awt.RelativePoint
import com.intellij.ui.awt.RelativeRectangle
import com.intellij.ui.components.JBPanelWithEmptyText
import com.intellij.ui.docking.DockContainer
import com.intellij.ui.docking.DockContainerFactory
import com.intellij.ui.docking.DockManager
import com.intellij.ui.docking.DockableContent
import com.intellij.ui.docking.impl.DockManagerImpl
import org.jdom.Element
import java.awt.BorderLayout
import java.awt.Rectangle
import java.awt.event.WindowEvent
import javax.swing.JComponent
import javax.swing.JFrame

internal const val PANEL_WINDOW = "toolbelt"
private const val CONTENT_TYPE = "toolbelt-panel"

/** The window as [ControlPanel] sees it. Tests have no windows, so they bring their own. */
internal interface PanelWindow {
    /** Fills the window while no tool window is visible. Its parents are the splitters that hold the tool windows. */
    val centre: PanelCentre
    val isActive: Boolean
    val bounds: Rectangle?
    fun toFront()

    /** Calls the opener's `onClose`, unless that is what called it. */
    fun close()

    fun interface Opener {
        /**
         * Shows a window that has a tool window pane with the ID [PANEL_PANE].
         * [onClose] runs when the user closes it, while the tool windows are still in it.
         * [onGone] runs when it has closed for whatever reason.
         */
        fun open(project: Project, strip: JComponent, bounds: Rectangle?, focus: Boolean, onClose: () -> Unit, onGone: () -> Unit): PanelWindow
    }
}

internal class PanelCentre : JBPanelWithEmptyText(BorderLayout()), NullableComponent {
    init {
        isFocusable = true
    }

    fun explain(state: PanelState) {
        val hasButtons = state.current?.seats?.isNotEmpty() == true
        emptyText.text = if (hasButtons) "No tool window is open in this tab" else "This tab is empty"
        if (hasButtons) emptyText.appendLine("Click a button at the side of the window to open one")
        emptyText.appendLine("Drag a tool window here by its button or header,")
        emptyText.appendLine("or right-click its header and choose Move to Control Panel")
    }

    /** Read whenever the splitters are laid out. True gives the space to the tool windows. */
    override fun isNull(): Boolean = generateSequence(parent) { it.parent }.takeWhile { it is ThreeComponentsSplitter }
        .any { it is ThreeComponentsSplitter && (it.firstComponent != null || it.lastComponent != null) }
}

/**
 * The window is one of the IDE's own, the kind that a detached editor tab gets. Such a window can hold docked tool
 * windows, with their buttons, headers and dividers, and lets you drag them in and out.
 *
 * There is no public way to get one without an editor. But the IDE reopens these windows at startup from a saved list,
 * and asks whoever registered the type of content to fill them. So this hands it a list with our window on it. The list
 * is only read when a type is registered and when a task's context is restored, which sets its own first.
 */
internal class DockPanelWindow private constructor(private val frame: JFrame, override val centre: PanelCentre) : PanelWindow {
    override val isActive: Boolean get() = frame.isActive
    override val bounds: Rectangle? get() = frame.takeIf { it.isShowing }?.bounds

    override fun toFront() {
        if (frame.extendedState and JFrame.ICONIFIED != 0) frame.extendedState = JFrame.NORMAL
        frame.toFront()
        frame.requestFocus()
    }

    override fun close() {
        // What the red button does. The window's own class can't be reached from here.
        frame.dispatchEvent(WindowEvent(frame, WindowEvent.WINDOW_CLOSING))
    }

    private class Container(private val onClose: () -> Unit, private val onGone: () -> Unit) : DockContainer.Persistent {
        val centre = PanelCentre()

        override fun getContainerComponent(): JComponent = centre
        override fun getAcceptArea(): RelativeRectangle = RelativeRectangle(centre)

        // Editor tabs and terminal tabs are dragged with this. Tool windows have a way of their own.
        override fun getContentResponse(content: DockableContent<*>, point: RelativePoint?) = DockContainer.ContentResponse.DENY
        override fun add(content: DockableContent<*>, dropTarget: RelativePoint?) = Unit

        // Yes would close the window along with its last tool window.
        override fun isEmpty(): Boolean = false
        override fun isDisposeWhenEmpty(): Boolean = false
        override fun closeAll() = onClose()

        // The window is the parent here, and this is the only time we are given it.
        override fun addListener(listener: DockContainer.Listener, parent: Disposable) {
            Disposer.register(parent) { onGone() }
        }

        override fun getDockContainerType(): String = CONTENT_TYPE
        override fun getState(): Element = Element("state")
    }

    companion object : PanelWindow.Opener {
        override fun open(
            project: Project, strip: JComponent, bounds: Rectangle?, focus: Boolean, onClose: () -> Unit, onGone: () -> Unit,
        ): PanelWindow {
            val registration = Disposer.newDisposable("Toolbelt control panel")
            val container = Container(onClose) {
                Disposer.dispose(registration)
                onGone()
            }
            val places = WindowStateService.getInstance(project)
            if (bounds != null && places.getBounds(PANEL_PANE) == null) places.putBounds(PANEL_PANE, bounds)

            val docks = DockManager.getInstance(project) as DockManagerImpl
            val others = docks.state.apply { getChildren("window").filter { it.getAttributeValue("id") == PANEL_WINDOW }.forEach { it.detach() } }
            try {
                // Registering would open the window if last session's list still had it, and take the focus with it.
                docks.loadState(Element("state"))
                docks.register(CONTENT_TYPE, object : DockContainerFactory.Persistent {
                    override fun createContainer(content: DockableContent<*>?): DockContainer = container
                    override fun loadContainerFrom(element: Element): DockContainer = container
                }, registration)
                docks.loadState(
                    Element("state").addContent(
                        Element("window").setAttribute("id", PANEL_WINDOW)
                            .setAttribute("withNorthPanel", "false").setAttribute("withToolWindowPane", "true")
                            .addContent(Element("content").setAttribute("type", CONTENT_TYPE)),
                    ),
                )
                docks.readState(focus)
            } catch (e: Throwable) {
                Disposer.dispose(registration)
                throw e
            } finally {
                docks.loadState(others)
            }
            val frame = ComponentUtil.getWindow(container.centre) as? JFrame
            if (frame == null || container.centre.parent !is ThreeComponentsSplitter) {
                frame?.dispatchEvent(WindowEvent(frame, WindowEvent.WINDOW_CLOSING))
                Disposer.dispose(registration)
                error("The window has no room for tool windows")
            }
            frame.title = "Control Panel: ${project.name}"
            (frame as? IdeFrame)?.statusBar?.component?.let { bar -> if (ComponentUtil.getWindow(bar) === frame) bar.parent.remove(bar) }
            frame.contentPane.add(strip, BorderLayout.NORTH)
            frame.validate()
            return DockPanelWindow(frame, container.centre)
        }
    }
}
