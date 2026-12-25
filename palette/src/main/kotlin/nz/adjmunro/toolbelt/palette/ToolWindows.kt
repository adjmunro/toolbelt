package nz.adjmunro.toolbelt.palette

import com.intellij.ide.ui.UISettings
import com.intellij.openapi.wm.ToolWindowAnchor
import com.intellij.openapi.wm.ToolWindowEP
import com.intellij.openapi.wm.ToolWindowType
import com.intellij.openapi.wm.WINDOW_INFO_DEFAULT_TOOL_WINDOW_PANE_ID
import com.intellij.openapi.wm.WindowInfo
import com.intellij.openapi.wm.impl.DesktopLayout
import com.intellij.openapi.wm.impl.ToolWindowImpl
import com.intellij.openapi.wm.impl.ToolWindowManagerImpl
import com.intellij.openapi.wm.impl.WindowInfoImpl
import com.intellij.openapi.wm.safeToolWindowPaneId
import com.intellij.toolWindow.ToolWindowDefaultLayoutManager
import com.intellij.toolWindow.ToolWindowPane
import com.intellij.ui.ExperimentalUI
import java.awt.Rectangle
import javax.swing.JComponent

/**
 * Reads and changes where the IDE has its tool windows. EDT only.
 *
 * This needs internal API. The public one can't say which window a tool window is in, let alone change it. `setLayout`
 * looks like the way to do it, but it gives the focus to the editor each time, which would bring the main window to the
 * front whenever you switch tabs. It also shows a tool window that it should move and hide in one go. So this works on
 * one tool window at a time: take it off the screen, change its entry in the live layout, put it back.
 */
internal class ToolWindows(private val manager: ToolWindowManagerImpl) {
    fun places(): Map<String, Place> = buildMap {
        for ((id, info) in manager.getLayout().getInfos()) put(id, placeOf(id, info, info.isShowStripeButton))
        for (id in manager.toolWindowIdSet - keys) {
            // It has no entry until it has been shown or had a button. One that isn't available gets its button later.
            val toolWindow = manager.getToolWindow(id) as? ToolWindowImpl ?: continue
            val info = toolWindow.windowInfo
            put(id, placeOf(id, info, info.isShowStripeButton && (!toolWindow.isAvailable || manager.isStripeButtonShow(toolWindow))))
        }
    }

    /**
     * Leaves a tool window alone if it is where it should be, so that a change to one doesn't disturb the others.
     * [rearrange] runs while the ones that move are off the screen, and makes sure that the cells they go to exist. The
     * tool windows in [redo] lose their cell to that, so they move even if they come back to one just like it.
     */
    fun arrange(targets: Map<String, Place>, redo: Set<String> = emptySet(), rearrange: () -> Unit = {}) {
        val now = places()
        val moving = targets.filter { (id, target) -> id in redo || now[id]?.isSettled(target) != true }
        for (id in moving.keys) takeOff(id)
        rearrange()
        val (shown, hidden) = moving.entries.sortedBy { it.value.home.order }.partition { it.value.visible }
        for ((id, target) in hidden) put(id, target)
        for ((id, target) in shown) put(id, target)
    }

    private fun placeOf(id: String, info: WindowInfo, button: Boolean): Place {
        val toolWindow = manager.getToolWindow(id)
        val ready = toolWindow != null && toolWindow.isAvailable
        val home = Home(
            id, info.safeToolWindowPaneId, info.anchor.side, info.isSplit, info.order, info.weight, info.sideWeight,
            info.type, info.internalType, info.isAutoHide, button,
        )
        return Place(home, visible = ready && toolWindow.isVisible, ready = ready)
    }

    private fun Place.isSettled(target: Place): Boolean {
        val (here, there) = home to target.home
        if (here.pane != there.pane || here.type != there.type || visible != target.visible) return false
        // The rest makes no difference to a tool window that has a pane to itself.
        return inPalette || here.side == there.side && here.split == there.split && here.button == there.button && here.autoHide == there.autoHide
    }

    private fun takeOff(id: String) {
        val toolWindow = manager.getToolWindow(id) ?: return
        if (toolWindow.isVisible || manager.isStripeButtonShow(toolWindow)) {
            manager.hideToolWindow(id = id, hideSide = false, moveFocus = false, removeFromStripe = true)
        }
    }

    private fun put(id: String, target: Place) {
        val toolWindow = manager.getToolWindow(id)
        val home = target.home
        if (toolWindow != null && manager.getLayout().getInfo(id) == null) manager.setVisibleOnLargeStripe(id, false)
        val info = manager.getLayout().getInfo(id) ?: return
        // The window it came from may be gone by now. A cell is always there, or will be.
        val pane = home.pane.takeIf { target.inPalette || manager.getToolWindowPane(it).paneId == it } ?: WINDOW_INFO_DEFAULT_TOOL_WINDOW_PANE_ID
        val order = if (home.order >= 0) home.order else nextOrder(pane, home.side)
        info.toolWindowPaneId = pane
        info.anchor = home.side.anchor
        info.isSplit = home.split
        info.order = order
        info.weight = home.weight
        info.sideWeight = home.sideWeight
        info.type = home.type
        info.internalType = home.internalType
        info.isAutoHide = home.autoHide
        info.isVisible = false
        info.isShowStripeButton = home.button
        if (toolWindow == null) return

        if (target.visible) {
            manager.showToolWindow(id)
        } else if (home.button && target.ready && !target.inPalette) {
            // Only a change of place makes a button, so give the IDE one to do.
            val others = neighbours(id, pane, home.side)
            info.order = order + 1
            manager.setVisibleOnLargeStripe(id, true)
            manager.setToolWindowAnchor(id, home.side.anchor, order)
            // That moves up everything from there on, even if the place was free. The next one to come home would then find
            // its own place taken by one that belongs after it.
            if (others.none { it.value == order }) for ((other, itsOrder) in others) {
                val moved = manager.getLayout().getInfo(other)?.takeIf { it.order != itsOrder } ?: continue
                moved.order = itsOrder
                if (manager.isToolWindowRegistered(other)) manager.setVisibleOnLargeStripe(other, moved.isShowStripeButton)
            }
        } else {
            manager.setVisibleOnLargeStripe(id, home.button)
        }
    }

    private fun nextOrder(pane: String, side: Side): Int = neighbours(null, pane, side).values.maxOfOrNull { it + 1 } ?: 0

    /** The others on that side, with their places in the row of buttons. */
    private fun neighbours(id: String?, pane: String, side: Side): Map<String, Int> = manager.getLayout().getInfos()
        .filter { (other, info) -> other != id && info.safeToolWindowPaneId == pane && info.anchor == side.anchor }.mapValues { it.value.order }

    /**
     * Where a tool window goes that is in a palette nobody knows. A layout that was saved while a palette was open says so in
     * every project it is used in. The cells of a palette are all on the left, so its place there means nothing.
     */
    fun defaultHome(id: String): Home {
        val info = ToolWindowDefaultLayoutManager.getInstance().getFactoryDefaultLayoutCopy().getInfo(id)
        if (info != null) return Home(id, side = info.anchor.side, split = info.isSplit, order = info.order, button = info.isShowStripeButton)
        val registered = ToolWindowEP.EP_NAME.extensionList.firstOrNull { it.id == id } ?: return Home(id)
        // The IDE still reads both of these for the same thing, and so do older plugins.
        @Suppress("DEPRECATION")
        return Home(id, side = registered.anchor?.let(ToolWindowAnchor::fromText)?.side ?: Side.LEFT, split = registered.side || registered.secondary)
    }

    // The main window, for the preview

    private val mainPane: ToolWindowPane get() = manager.getToolWindowPane(WINDOW_INFO_DEFAULT_TOOL_WINDOW_PANE_ID)

    /** The editor, the tool windows around it and the strips of buttons, but not the toolbar or the status bar. */
    val dockBounds: Rectangle get() = ((mainPane.parent as? JComponent) ?: mainPane).boundsOnScreen()

    /** What [home] would take up in the main window, or everything between the strips if it isn't docked there. */
    fun dockArea(home: Home): Rectangle {
        val pane = mainPane
        val all = pane.boundsOnScreen()
        if (home.type != ToolWindowType.DOCKED || home.pane != WINDOW_INFO_DEFAULT_TOOL_WINDOW_PANE_ID) return all
        fun shown(side: Side) = manager.toolWindowIdSet.mapNotNull(::toolWindow)
            .filter { it.isVisible && it.type == ToolWindowType.DOCKED && it.anchor == side.anchor && manager.getToolWindowPane(it) === pane }

        fun sizeOf(side: Side) = shown(side).firstOrNull()?.let(pane::getComponentSize)
        val area = Rectangle(all)
        val whole = pane.rootPane.size
        // One that shares its side with another takes over the size that this side has.
        val sharing = shown(home.side).firstOrNull { it.isSplitMode != home.split }
        val now = if (sharing == null) null else sizeOf(home.side)
        val wide = UISettings.getInstance().wideScreenSupport
        if (home.side.isVertical) {
            area.height = now?.height ?: (whole.height * weightOf(home)).toInt()
            if (home.side == Side.BOTTOM) area.y = all.y + all.height - area.height
            if (wide) {
                val left = sizeOf(Side.LEFT)?.width ?: 0
                area.x += left
                area.width -= left + (sizeOf(Side.RIGHT)?.width ?: 0)
            }
        } else {
            area.width = now?.width ?: (whole.width * weightOf(home)).toInt()
            if (home.side == Side.RIGHT) area.x = all.x + all.width - area.width
            if (!wide) area.height -= sizeOf(Side.BOTTOM)?.height ?: 0
        }
        if (sharing == null) return area
        val other = sharing.windowInfo.sideWeight
        val first = if (home.split) other / (other + home.sideWeight) else home.sideWeight
        val part = if (home.side.isVertical) (if (home.split) Side.RIGHT else Side.LEFT) else if (home.split) Side.BOTTOM else Side.TOP
        return area.part(part, if (home.split) 1 - first else first)
    }

    /** As the IDE does it when it opens a tool window. */
    private fun weightOf(home: Home): Float {
        val settings = UISettings.getInstance()
        val own = if (ExperimentalUI.isNewUI()) settings.rememberSizeForEachToolWindowNewUI else settings.rememberSizeForEachToolWindowOldUI
        val weight = if (own) home.weight else manager.getLayout().getUnifiedAnchorWeight(home.side.anchor)
        return if (weight <= 0 || weight >= 1) WindowInfoImpl.DEFAULT_WEIGHT else weight
    }

    fun toolWindow(id: String): ToolWindowImpl? = manager.getToolWindow(id) as? ToolWindowImpl

    fun activate(id: String) {
        manager.getToolWindow(id)?.activate(null)
    }

    val activeId: String? get() = manager.activeToolWindowId

    /** Whether it was opened by something that wants the focus in it, such as its shortcut. */
    fun wantsFocus(id: String): Boolean = manager.getLayout().getInfo(id)?.isActiveOnStart == true

    /** What "Hide All Tool Windows" will bring back when it is used again. Null if it isn't in effect. */
    val hiddenByHideAll: DesktopLayout? get() = manager.layoutToRestoreLater

    /** Does what the action would have done, had it not found the tool windows of a palette still to hide. */
    fun undoHideAll(layout: DesktopLayout) {
        manager.setLayout(layout.copy())
        manager.layoutToRestoreLater = null
    }
}

private val ToolWindowAnchor.side: Side
    get() = when (this) {
        ToolWindowAnchor.RIGHT -> Side.RIGHT
        ToolWindowAnchor.BOTTOM -> Side.BOTTOM
        ToolWindowAnchor.TOP -> Side.TOP
        else -> Side.LEFT
    }

private val Side.anchor: ToolWindowAnchor
    get() = when (this) {
        Side.LEFT -> ToolWindowAnchor.LEFT
        Side.RIGHT -> ToolWindowAnchor.RIGHT
        Side.BOTTOM -> ToolWindowAnchor.BOTTOM
        Side.TOP -> ToolWindowAnchor.TOP
    }
