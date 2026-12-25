package dev.toolbelt.palette

import com.intellij.ide.IdeEventQueue
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowType
import com.intellij.openapi.wm.WindowManager
import com.intellij.ui.ComponentUtil
import com.intellij.util.ui.JBUI
import java.awt.AWTEvent
import java.awt.Component
import java.awt.Dimension
import java.awt.Frame
import java.awt.KeyboardFocusManager
import java.awt.Point
import java.awt.Rectangle
import java.awt.Window
import java.awt.event.ComponentEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import java.awt.event.WindowEvent
import javax.swing.JComponent
import javax.swing.RootPaneContainer
import javax.swing.SwingUtilities
import javax.swing.Timer

/**
 * Snaps windows together and splits them apart with the mouse.
 *
 * It listens to the event queue rather than to components, because the drags begin in several places that aren't ours:
 * the header of a tool window, its button in the main window, or the window that the IDE floats it in. Nothing changes
 * until the button is let go, except that a window follows the mouse.
 */
internal class Dragging(private val palettes: Palettes) {
    private var drag: Drag? = null

    /** The last mouse event, while a button is down. macOS has the answer when this doesn't. */
    private var mouse: Pointer? = null

    /** Tests have no mouse. */
    var systemPointer: () -> Pointer? = Pointer::ofSystem

    /** Tests must not open windows. */
    var makeLabel: (String) -> DragLabel? = ::DragLabel

    /** Windows from the one used last to the one used first. The nearest thing to knowing which one is on top. */
    private val order = ArrayList<Window>()

    /** The event that was a part of one of our drags, and that nobody else should act on. */
    private var ours: AWTEvent? = null

    fun listen(parent: Disposable) {
        val queue = IdeEventQueue.getInstance()
        // The main window keeps the events of its own drags from the dispatchers after it, so look at them before that. But
        // only a dispatcher can hold an event back. This one comes before those of the palettes' windows, which are newer.
        queue.addPreprocessor(object : IdeEventQueue.NonLockedEventDispatcher {
            override fun dispatch(e: AWTEvent): Boolean {
                ours = e.takeIf(::handle)
                return false
            }
        }, parent)
        queue.addDispatcher(object : IdeEventQueue.NonLockedEventDispatcher {
            override fun dispatch(e: AWTEvent): Boolean = e === ours
        }, parent)
        Disposer.register(parent) {
            cancel()
            order.clear()
        }
    }

    /** True keeps the event from everyone else. */
    private fun handle(event: AWTEvent): Boolean {
        return try {
            when (event) {
                is MouseEvent -> handle(event)
                is KeyEvent -> event.id == KeyEvent.KEY_PRESSED && event.keyCode == KeyEvent.VK_ESCAPE && cancel()
                is WindowEvent -> {
                    if (event.id == WindowEvent.WINDOW_ACTIVATED) event.window.let { order.remove(it); order.add(0, it) }
                    if (event.id == WindowEvent.WINDOW_CLOSED) order.remove(event.window)
                    false
                }
                is ComponentEvent -> {
                    if (event.id == ComponentEvent.COMPONENT_MOVED) (event.component as? Window)?.let(::moved)
                    false
                }
                else -> false
            }
        } catch (e: Exception) {
            cancel()
            logger<Dragging>().error("Dragging a palette went wrong", e)
            false
        }
    }

    private fun handle(event: MouseEvent): Boolean {
        when (event.id) {
            MouseEvent.MOUSE_PRESSED -> {
                cancel()
                mouse = Pointer.of(event)
                if (event.button == MouseEvent.BUTTON1 && !event.isPopupTrigger && palettes.isActive) drag = begin(event)
            }
            MouseEvent.MOUSE_DRAGGED -> {
                val pointer = Pointer.of(event).also { mouse = it }
                val drag = drag ?: return false
                drag.follow(pointer)
                return drag.isOurs && drag.hasBegun
            }
            MouseEvent.MOUSE_RELEASED -> {
                mouse = null
                // Everyone hears about the release. The IDE has seen the press as well, and would think it still goes on.
                drag?.finish(Pointer.of(event))
                drag = null
            }
        }
        return false
    }

    private fun cancel(): Boolean {
        val drag = drag ?: return false
        this.drag = null
        drag.cancel()
        return drag.hasBegun && drag.isOurs
    }

    // What a drag takes along

    private fun begin(event: MouseEvent): Drag? {
        val window = ComponentUtil.getWindow(event.component) ?: return null
        val palette = palettes.paletteIn(window)
        val root = (window as? RootPaneContainer)?.rootPane ?: return null
        val pointer = Pointer.of(event)
        if (palette != null) {
            val view = palettes.view(palette) ?: return null
            val inStrip = pointer.at.toLocal(view.strip)
            if (view.strip.contains(inStrip)) {
                if (view.strip.isOnButton(inStrip)) return null
                val tab = view.strip.tabAt(inStrip)
                // The only tab is the whole palette.
                if (tab == null || view.strip.tabs.size == 1) return WindowDrag(Cargo.Whole(palette), window, pointer)
                val front = Source(Site.Window.OfPalette(palette), null)
                return CargoDrag(Cargo.Tab(tab.id), front, tab.name, Dimension(window.size), pointer, isOurs = true)
            }
        }
        val point = pointer.at.toLocal(root.layeredPane)
        val toolWindow = PlatformInternals.draggableAt(SwingUtilities.getDeepestComponentAt(root.layeredPane, point.x, point.y)) ?: return null
        val title = palettes.title(toolWindow.id)
        if (palette != null) {
            val tab = palettes.view(palette)?.front ?: return null
            val size = tab.cells[toolWindow.id]?.size ?: return null
            val source = Source(Site.Window.OfPalette(palette), toolWindow.id)
            return CargoDrag(Cargo.ToolWindow(toolWindow.id, tab.tab), source, title, size, pointer, isOurs = true)
        }
        // One that floats takes its window along, and that is handled in [moved].
        if (toolWindow.type == ToolWindowType.FLOATING || toolWindow.type == ToolWindowType.WINDOWED) return null
        if (toolWindow.project !== palettes.ideProject) return null
        return CargoDrag(Cargo.ToolWindow(toolWindow.id), null, title, Dimension(), pointer, isOurs = false)
    }

    /** A window that moves while the button is down is being dragged, unless it is us who move it or it's being resized. */
    private fun moved(window: Window) {
        if (drag?.hasBegun == true || !palettes.isActive) return
        val pointer = mouse ?: systemPointer() ?: return
        if (!pointer.down) return
        val palette = palettes.paletteIn(window)
        val cargo = if (palette != null) Cargo.Whole(palette) else Cargo.ToolWindow(floatingIn(window) ?: return)
        drag = WatchedDrag(cargo, window, pointer)
    }

    private fun floatingIn(window: Window): String? = palettes.toolWindowIds.firstOrNull { id ->
        val toolWindow = palettes.toolWindow(id)
        toolWindow != null && toolWindow.isVisible && toolWindow.floats && ComponentUtil.getWindow(toolWindow.decoratorComponent) === window
    }

    private val ToolWindow.floats get() = type == ToolWindowType.FLOATING || type == ToolWindowType.WINDOWED

    // Where it can go

    private fun sites(except: Window?, withMain: Boolean): List<Pair<Site, Window>> {
        val found = ArrayList<Pair<Site, Window>>()
        for (palette in palettes.state.recent) {
            val frame = palettes.frame(palette.id)?.takeIf { it !== except && it.canBeSeen } ?: continue
            val view = palettes.view(palette.id) ?: continue
            val cells = view.front?.cells?.values?.filter { it.isVisible }?.associate { it.id to it.boundsOnScreen() }.orEmpty()
            found += Site(
                Site.Window.OfPalette(palette.id), frame.bounds, view.strip.boundsOnScreen(), view.strip.tabs.map { it.boundsOnScreen() },
                view.contentBounds, cells,
            ) to frame
        }
        for (id in palettes.toolWindowIds) {
            val toolWindow = palettes.toolWindow(id)?.takeIf { it.isVisible && it.floats } ?: continue
            val component = toolWindow.decoratorComponent as? JComponent ?: continue
            val window = ComponentUtil.getWindow(component)?.takeIf { it !== except && it.canBeSeen } ?: continue
            val area = component.boundsOnScreen()
            found += Site(Site.Window.OfToolWindow(id), window.bounds, content = area, cells = mapOf(id to area)) to window
        }
        if (withMain) {
            val main = WindowManager.getInstance().getFrame(palettes.ideProject)
            if (main != null && main.canBeSeen) found += Site(Site.Window.Main, main.bounds) to main
        }
        return found.sortedBy { (_, window) -> order.indexOf(window).let { if (it < 0) Int.MAX_VALUE else it } }
    }

    private fun drop(cargo: Cargo, landing: Landing) {
        // Later, with the lock that changes to tool windows need, and when the IDE is done with the release.
        ApplicationManager.getApplication().invokeLater({
            when (val spot = landing.spot) {
                is Spot.Dock -> palettes.drop(cargo, Target.Main(spot.side, spot.split))
                is Spot.Beside -> tabOf(landing)?.let { tab ->
                    if (spot.toolWindow == null || palettes.state.tab(tab)?.root != null) palettes.drop(cargo, Target.Edge(tab, spot.side, spot.toolWindow, spot.share), landing.joined)
                }
                is Spot.InStrip -> tabOf(landing)?.let { tab ->
                    palettes.state.paletteOf(tab)?.let { palettes.drop(cargo, Target.Strip(it.id, spot.index)) }
                }
            }
        }, palettes.ideProject.disposed)
    }

    /** The front tab of the window it landed on, which may only now become a palette. */
    private fun tabOf(landing: Landing): Int? = when (val window = landing.window) {
        is Site.Window.OfPalette -> palettes.state.palette(window.id)?.front?.id
        is Site.Window.OfToolWindow -> ComponentUtil.getWindow(palettes.toolWindow(window.id)?.decoratorComponent)?.let { palettes.adopt(window.id, it.bounds) }
        is Site.Window.Main -> null
    }

    // The kinds of drag

    private abstract inner class Drag(val cargo: Cargo, private val pressed: Pointer) {
        /** Whether this moves things itself, and not the IDE or macOS. */
        abstract val isOurs: Boolean
        var hasBegun = false
            protected set
        protected val preview = DropPreview()
        protected var outcome: Outcome = Outcome.Stays

        fun follow(pointer: Pointer) {
            if (!hasBegun && pointer.at.distance(pressed.at) < JBUI.scale(DEAD_ZONE)) return
            hasBegun = true
            move(pointer.at)
            val sites = sites()
            outcome = if (pointer.shift) Outcome.Free else find(pointer.at, sites.map { it.first })
            val landing = (outcome as? Outcome.Lands)?.landing
            preview.show(sites.firstOrNull { it.first.window == landing?.window }?.second, landing?.area)
        }

        fun finish(pointer: Pointer) {
            if (hasBegun) follow(pointer)
            val end = outcome
            end()
            if (!hasBegun) return
            when (end) {
                is Outcome.Lands -> land(end.landing)
                is Outcome.Free -> release(pointer.at)
                is Outcome.Stays -> Unit
            }
        }

        fun cancel() {
            end()
            if (hasBegun) putBack()
        }

        private fun end() {
            preview.hide()
            stop()
        }

        protected abstract fun sites(): List<Pair<Site, Window>>
        protected abstract fun find(at: Point, sites: List<Site>): Outcome
        protected open fun move(at: Point) = Unit
        protected open fun land(landing: Landing) = drop(cargo, landing)

        /** Over nothing. */
        protected open fun release(at: Point) = Unit
        protected open fun putBack() = Unit
        protected open fun stop() = Unit
    }

    /** A tool window or a tab. A label follows the mouse. */
    private inner class CargoDrag(
        cargo: Cargo, private val source: Source?, title: String, private val size: Dimension, pressed: Pointer, override val isOurs: Boolean,
    ) : Drag(cargo, pressed) {
        // The IDE shows a picture of its own.
        private val label = if (isOurs) makeLabel(title) else null

        override fun sites() = sites(except = null, withMain = isOurs)
        override fun find(at: Point, sites: List<Site>) = land(at, sites, source = source)

        override fun move(at: Point) {
            label?.moveTo(at)
        }

        override fun land(landing: Landing) {
            if (!isOurs) cancelIdeDrag()
            super.land(landing)
        }

        override fun release(at: Point) {
            if (!isOurs) return
            val bounds = Rectangle(at.x - GRIP, at.y - GRIP, maxOf(size.width, MIN_WIDTH), maxOf(size.height, MIN_HEIGHT))
            ApplicationManager.getApplication().invokeLater({ palettes.drop(cargo, Target.NewPalette(Bounds(bounds)), bounds) }, palettes.ideProject.disposed)
        }

        override fun stop() {
            label?.dispose()
        }

        /** Or it would float the tool window first. Esc is how a user would do it, and only the IDE's own drags hear this one. */
        private fun cancelIdeDrag() {
            val focus = KeyboardFocusManager.getCurrentKeyboardFocusManager()
            val component: Component = focus.focusOwner ?: focus.activeWindow ?: return
            focus.dispatchEvent(KeyEvent(component, KeyEvent.KEY_PRESSED, System.currentTimeMillis(), 0, KeyEvent.VK_ESCAPE, KeyEvent.CHAR_UNDEFINED))
        }
    }

    /** A palette by its strip. */
    private inner class WindowDrag(cargo: Cargo.Whole, private val window: Window, pressed: Pointer) : Drag(cargo, pressed) {
        private val start = window.location
        private val grip = Point(pressed.at.x - start.x, pressed.at.y - start.y)
        override val isOurs get() = true
        override fun sites() = sites(except = window, withMain = true)
        override fun find(at: Point, sites: List<Site>) = land(at, sites, moving = window.bounds)
        override fun move(at: Point) = window.setLocation(at.x - grip.x, at.y - grip.y)
        override fun putBack() = window.setLocation(start.x, start.y)
    }

    /** A window that something else moves: the IDE by the header, or macOS by the title bar, which sends no mouse events. */
    private inner class WatchedDrag(cargo: Cargo, private val window: Window, pressed: Pointer) : Drag(cargo, pressed) {
        private val size = window.size
        private val timer = Timer(INTERVAL) { watch() }
        override val isOurs get() = false

        init {
            hasBegun = true
            timer.start()
        }

        private fun watch() {
            // Java may know, and then it also says when the button is let go.
            if (mouse != null) return
            val pointer = systemPointer()
            when {
                drag !== this || pointer == null || window.size != size || !window.isShowing -> if (drag === this) this@Dragging.cancel() else timer.stop()
                pointer.down -> follow(pointer)
                else -> {
                    drag = null
                    finish(pointer)
                }
            }
        }

        override fun sites() = sites(except = window, withMain = true)
        override fun find(at: Point, sites: List<Site>) = if (window.size == size) land(at, sites, moving = window.bounds) else Outcome.Stays
        override fun stop() = timer.stop()
    }

    private companion object {
        const val DEAD_ZONE = 7
        const val INTERVAL = 30

        /** How far into a new palette the pointer is, so that it is over the strip. */
        const val GRIP = 18
        const val MIN_WIDTH = 320
        const val MIN_HEIGHT = 240
    }
}

/** One in the Dock still has the place on the screen that it left. */
private val Window.canBeSeen: Boolean get() = isShowing && (this as? Frame)?.let { it.extendedState and Frame.ICONIFIED == 0 } != false

private fun Point.toLocal(component: Component): Point = Point(this).also { SwingUtilities.convertPointFromScreen(it, component) }
