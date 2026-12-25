package dev.toolbelt.zen

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.components.SerializablePersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowAnchor
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.ToolWindowType
import com.intellij.openapi.wm.WINDOW_INFO_DEFAULT_TOOL_WINDOW_PANE_ID
import com.intellij.openapi.wm.ex.ToolWindowManagerEx
import com.intellij.openapi.wm.ex.ToolWindowManagerListener
import com.intellij.openapi.wm.ex.ToolWindowManagerListener.ToolWindowManagerEventType
import com.intellij.openapi.wm.impl.WindowInfoImpl
import com.intellij.util.xmlb.annotations.Attribute
import com.intellij.util.xmlb.annotations.Tag
import com.intellij.util.xmlb.annotations.XCollection
import kotlin.math.abs

/**
 * One project's tool windows in zen mode. EDT only.
 *
 * The list of hidden ones is saved in the file where the IDE saves the layout itself, so the two can't disagree
 * after a crash. A project that is closed when zen mode ends gets its tool windows back when it next opens.
 */
@Service(Service.Level.PROJECT)
@State(name = "ToolbeltZenToolWindows", storages = [Storage(StoragePathMacros.PRODUCT_WORKSPACE_FILE)])
internal class ZenToolWindows(private val project: Project) :
    SerializablePersistentStateComponent<ZenToolWindows.Data>(Data()) {
    data class Data(
        @JvmField
        @field:XCollection(propertyElementName = "hidden", elementName = "toolWindow", valueAttributeName = "id")
        val hidden: List<String> = emptyList(),
        /** Sizes from before zen mode. */
        @JvmField
        @field:XCollection(propertyElementName = "sizes")
        val sizes: List<Size> = emptyList(),
    )

    /** As the IDE has them, in fractions of the window and of the side that two tool windows share. */
    @Tag("size")
    data class Size(
        @JvmField @field:Attribute val id: String = "",
        @JvmField @field:Attribute val weight: Float = 0f,
        @JvmField @field:Attribute val sideWeight: Float = 0f,
    )

    /** Where a tool window sits. The IDE shows one at a time in each. */
    private data class Slot(val anchor: ToolWindowAnchor, val split: Boolean, val type: ToolWindowType)

    private val zen get() = ZenMode.getInstance()
    private val manager get() = ToolWindowManager.getInstance(project) as? ToolWindowManagerEx

    /** True while the changes are our own, so the listener leaves them alone. */
    private var changing = false

    /** What has opened without the focus and hasn't been looked at yet. */
    private val opened = LinkedHashSet<String>()

    /** What the user has opened while the rest is hidden. */
    private var open = emptyMap<String, Slot>()

    fun update() {
        val manager = manager ?: return
        opened.clear()
        if (zen.isRevealed) reveal(manager) else hide(manager, visible(manager).keys)
    }

    /** Zen mode is over. Also called for a project that wasn't open when that happened. */
    fun leave() {
        val manager = manager ?: return
        opened.clear()
        restoreSizes(manager)
        reveal(manager, secondFirst = true)
        // What is left either lost its place to a tool window the user has opened since, or isn't there yet.
        for (id in state.hidden) {
            if (manager.getToolWindow(id) != null) continue
            // The IDE shows it when it turns up, as it would have without zen mode.
            info(manager, id)?.isVisible = true
        }
        updateState { Data() }
    }

    /**
     * The window has a different height in zen mode, and the IDE rounds sizes to whole pixels in between. Without
     * this, the divider between two tool windows creeps along by a pixel each time.
     */
    private fun restoreSizes(manager: ToolWindowManagerEx) {
        val changed = state.sizes.mapNotNull { before ->
            val now = info(manager, before.id) ?: return@mapNotNull null
            // More than rounding means that the user has moved a divider.
            fun restored(before: Float, now: Float) = if (abs(before - now) < 0.01f) before else now
            val weight = restored(before.weight, now.weight)
            val sideWeight = restored(before.sideWeight, now.sideWeight)
            if (weight == now.weight && sideWeight == now.sideWeight) null else Size(before.id, weight, sideWeight)
        }
        if (changed.isEmpty()) return
        // The IDE only takes in a size when it shows the tool window.
        hide(manager, visible(manager).keys)
        for (size in changed) {
            val info = info(manager, size.id) ?: continue
            info.weight = size.weight
            info.sideWeight = size.sideWeight
        }
    }

    fun projectOpened() {
        if (zen.isOn) update() else if (state.hidden.isNotEmpty()) leave()
    }

    private fun hide(manager: ToolWindowManagerEx, ids: Collection<String>) {
        // Of two that share a side, the second one goes first and comes back last. The IDE then remembers where the
        // divider was. The other way round it works it out again from rounded sizes, and it moves by a few pixels.
        val inOrder = ids.sortedByDescending { manager.getToolWindow(it)?.isSplitMode == true }
        remember(inOrder + (state.hidden - ids.toSet()))
        val known = state.sizes.mapTo(HashSet()) { it.id }
        val new = (ids - known).mapNotNull { id -> info(manager, id)?.let { Size(id, it.weight, it.sideWeight) } }
        if (new.isNotEmpty()) updateState { it.copy(sizes = it.sizes + new) }
        change {
            // Otherwise closing one tool window brings back an earlier one from the same place.
            manager.clearSideStack()
            // Takes the focus to the editor if it was in the tool window.
            for (id in inOrder) manager.hideToolWindow(id, false)
        }
        open = visible(manager)
    }

    /**
     * With [secondFirst], of two that share a side the second one comes back first. The IDE then sets the divider
     * from their saved sizes, and not from where it last was.
     */
    private fun reveal(manager: ToolWindowManagerEx, secondFirst: Boolean = false) {
        val waiting = mutableListOf<String>()
        change {
            for (id in state.hidden.sortedBy { (manager.getToolWindow(it)?.isSplitMode == true) != secondFirst }) {
                val toolWindow = manager.getToolWindow(id)
                if (toolWindow == null || !toolWindow.isAvailable) {
                    waiting += id
                    continue
                }
                val slot = slot(manager, toolWindow)
                // The user has opened it already, or moved it out of the main window.
                if (toolWindow.isVisible || slot == null) continue
                // Showing it would push out the one the user has put there since.
                if (slot in visible(manager).values) waiting += id else toolWindow.show()
            }
        }
        remember(waiting)
        open = emptyMap()
    }

    /** A tool window has just appeared, but the IDE isn't done with it yet. */
    fun shown(toolWindow: ToolWindow) {
        val manager = manager ?: return
        if (changing || !zen.isHiding || slot(manager, toolWindow) == null) return
        // The IDE sets this before it shows a tool window that gets the focus next.
        if (info(manager, toolWindow.id)?.isActiveOnStart == true) return
        opened += toolWindow.id
        // While a project opens, tool windows appear without the event that stateChanged waits for.
        ApplicationManager.getApplication().invokeLater({ settle(manager) }, ModalityState.nonModal(), project.disposed)
    }

    /** The IDE is done with a change. Still the same event, so what is hidden here was never painted. */
    fun stateChanged(change: ToolWindowManagerEventType) {
        val manager = manager ?: return
        if (changing || !zen.isHiding || change == ToolWindowManagerEventType.MovedOrResized) return
        if (change == ToolWindowManagerEventType.SetLayout) {
            // The user picked a whole new arrangement. That is what double Esc should bring back now.
            remember(emptyList())
            open = emptyMap()
        }
        settle(manager)
    }

    private fun settle(manager: ToolWindowManagerEx) {
        if (!zen.isHiding) return
        val now = visible(manager)
        // If one took the place of a tool window the user was looking at, hiding it would leave a hole. Let it be.
        val replaced = open.filterKeys { it !in now }.values.toSet()
        val waits = opened.filter { it in now && now[it] !in replaced }
        opened.clear()
        if (waits.isEmpty()) open = now else hide(manager, waits)
    }

    private fun visible(manager: ToolWindowManagerEx): Map<String, Slot> {
        val result = LinkedHashMap<String, Slot>()
        for (id in manager.toolWindowIdSet) {
            val toolWindow = manager.getToolWindow(id) ?: continue
            if (toolWindow.isVisible) result[id] = slot(manager, toolWindow) ?: continue
        }
        return result
    }

    /** Null for one that floats, has its own window, or sits in a window other than the main one. */
    private fun slot(manager: ToolWindowManagerEx, toolWindow: ToolWindow): Slot? {
        if (toolWindow.type != ToolWindowType.DOCKED && toolWindow.type != ToolWindowType.SLIDING) return null
        val pane = info(manager, toolWindow.id)?.toolWindowPaneId ?: WINDOW_INFO_DEFAULT_TOOL_WINDOW_PANE_ID
        if (pane != WINDOW_INFO_DEFAULT_TOOL_WINDOW_PANE_ID) return null
        return Slot(toolWindow.anchor, toolWindow.isSplitMode, toolWindow.type)
    }

    /**
     * Internal API: the IDE's own record of a tool window, which it goes by when it shows it. ToolWindow doesn't
     * say which window it is in or whether it is about to get the focus, and has no way to set a size.
     */
    private fun info(manager: ToolWindowManagerEx, id: String): WindowInfoImpl? = manager.getLayout().getInfo(id)

    private fun remember(hidden: List<String>) {
        if (hidden != state.hidden) updateState { it.copy(hidden = hidden) }
    }

    private fun change(action: () -> Unit) {
        changing = true
        try {
            action()
        } finally {
            changing = false
        }
    }
}

internal class ZenToolWindowListener(private val project: Project) : ToolWindowManagerListener {
    override fun toolWindowShown(toolWindow: ToolWindow) = project.service<ZenToolWindows>().shown(toolWindow)

    override fun stateChanged(toolWindowManager: ToolWindowManager, changeType: ToolWindowManagerEventType) =
        project.service<ZenToolWindows>().stateChanged(changeType)
}

/** For a project that opens while zen mode is on, or that was closed when it ended. */
internal class ZenStartup : ProjectActivity {
    override suspend fun execute(project: Project) {
        ZenMode.getInstance().awaitResumed()
        // Runs once the project's tool windows are there.
        ToolWindowManager.getInstance(project).invokeLater { project.service<ZenToolWindows>().projectOpened() }
    }
}
