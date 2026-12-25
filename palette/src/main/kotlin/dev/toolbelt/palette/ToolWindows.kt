package dev.toolbelt.palette

import com.intellij.openapi.wm.ToolWindowAnchor
import com.intellij.openapi.wm.WINDOW_INFO_DEFAULT_TOOL_WINDOW_PANE_ID
import com.intellij.openapi.wm.WindowInfo
import com.intellij.openapi.wm.impl.ToolWindowImpl
import com.intellij.openapi.wm.impl.ToolWindowManagerImpl
import com.intellij.openapi.wm.safeToolWindowPaneId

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
            info.order = order + 1
            manager.setVisibleOnLargeStripe(id, true)
            manager.setToolWindowAnchor(id, home.side.anchor, order)
        } else {
            manager.setVisibleOnLargeStripe(id, home.button)
        }
    }

    private fun nextOrder(pane: String, side: Side): Int =
        manager.getLayout().getInfos().values.filter { it.safeToolWindowPaneId == pane && it.anchor == side.anchor }.maxOfOrNull { it.order + 1 } ?: 0

    fun toolWindow(id: String): ToolWindowImpl? = manager.getToolWindow(id) as? ToolWindowImpl

    fun activate(id: String) {
        manager.getToolWindow(id)?.activate(null)
    }

    val activeId: String? get() = manager.activeToolWindowId

    /** Whether it was opened by something that wants the focus in it, such as its shortcut. */
    fun wantsFocus(id: String): Boolean = manager.getLayout().getInfo(id)?.isActiveOnStart == true

    /** What "Hide All Tool Windows" will bring back when it is used again. Null if it isn't in effect. */
    val hiddenByHideAll: Any? get() = manager.layoutToRestoreLater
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
