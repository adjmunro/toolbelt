package dev.toolbelt.panel

import com.intellij.ide.plugins.DynamicPluginListener
import com.intellij.ide.plugins.IdeaPluginDescriptor
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.ControlFlowException
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectCloseListener
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.ex.ToolWindowManagerListener
import com.intellij.openapi.wm.ex.ToolWindowManagerListener.ToolWindowManagerEventType
import com.intellij.openapi.wm.impl.ToolWindowManagerImpl
import com.intellij.util.ui.UIUtil
import org.jetbrains.annotations.TestOnly

/**
 * A project's control panel. EDT only.
 *
 * [PanelState] says what the panel should look like. After any change, whoever made it, [settle] makes the IDE match. What
 * the user does with the mouse or a shortcut comes in through [absorb] first. A second round finds nothing to do, so the
 * two can't chase each other.
 */
@Service(Service.Level.PROJECT)
internal class ControlPanel(private val project: Project) : Disposable {
    private val store = PanelStore.getInstance(project)
    private var window: PanelWindow? = null
    private var tools: ToolWindows? = null
    private var proportions: Proportions? = null
    private var strip: TabStrip? = null

    /** Where everything was when we last looked. */
    private var before: Map<String, Place> = emptyMap()

    /** Kept while the project is open, for a tool window that an old layout puts back in a panel that has closed. */
    private val formerHomes = HashMap<String, Home>()
    private var shape: Any? = null
    private var hiddenByHideAll: Any? = null

    private var arranging = false
    private var syncPending = false
    private var replaced = false

    /** Between "about to save and close the project" and its end. */
    private var packed = false

    @TestOnly
    var opener: PanelWindow.Opener = DockPanelWindow

    var state: PanelState
        get() = store.state
        private set(value) {
            store.save(value)
            if (value.open) LastPanel.getInstance().save(value, null)
        }

    val isOpen: Boolean get() = window != null

    init {
        PanelFeature.onToggle(this) { enabled ->
            UIUtil.invokeLaterIfNeeded {
                if (project.isDisposed) return@invokeLaterIfNeeded
                if (enabled) restore() else close(comeBack = true)
            }
        }
        val app = ApplicationManager.getApplication().messageBus.connect(this)
        app.subscribe(DynamicPluginListener.TOPIC, object : DynamicPluginListener {
            override fun beforePluginUnload(pluginDescriptor: IdeaPluginDescriptor, isUpdate: Boolean) {
                if (pluginDescriptor.pluginClassLoader === ControlPanel::class.java.classLoader) close(comeBack = true)
            }
        })
        app.subscribe(ProjectCloseListener.TOPIC, object : ProjectCloseListener {
            override fun projectClosingBeforeSave(project: Project) {
                if (project === this@ControlPanel.project) packUp()
            }
        })
        project.messageBus.connect(this).subscribe(ToolWindowManagerListener.TOPIC, Listener())
    }

    // Opening and closing

    /** When the project opens, or the feature is switched on. */
    fun restore() {
        if (!PanelFeature.isEnabled || isOpen) return
        if (state.open) open(focus = false) else sendStraysHome()
    }

    /** False if this IDE won't let us. */
    fun open(focus: Boolean = true): Boolean {
        window?.let {
            if (focus) it.toFront()
            return true
        }
        val manager = ToolWindowManager.getInstance(project) as? ToolWindowManagerImpl ?: return false
        return try {
            // After a crash the IDE's layout still says that tool windows are in the panel, and as there is none yet, it has
            // put them in the main window. They would be left behind there if the panel turned up now.
            sendStraysHome()
            val tools = ToolWindows(manager)
            val strip = TabStrip(this)
            val window = opener.open(project, strip, LastPanel.getInstance().bounds, focus, ::windowClosing, ::windowGone)
            this.tools = tools
            this.strip = strip
            this.window = window
            proportions = Proportions(window.centre)
            before = tools.places()
            hiddenByHideAll = tools.hiddenByHideAll
            shape = null
            state = startingState()
            settle()
            true
        } catch (e: Throwable) {
            if (e is ControlFlowException) throw e
            // All of this rests on internals of the IDE, and a later version may have changed them.
            logger<ControlPanel>().warn("The control panel can't open", e)
            runCatching { close() }
            NotificationGroupManager.getInstance().getNotificationGroup("Toolbelt control panel")
                .createNotification("The control panel can't open in this version of the IDE", NotificationType.WARNING)
                .notify(project)
            false
        }
    }

    private fun startingState(): PanelState {
        val old = state.copy(open = true, selected = state.selected.coerceIn(0, maxOf(0, state.tabs.lastIndex)))
        if (old.tabs.isNotEmpty()) return old
        val last = LastPanel.getInstance().state
        return if (last.tabs.isEmpty()) old.withNewTab() else old.copy(tabs = last.tabs, selected = last.selected.coerceIn(last.tabs.indices))
    }

    /** [comeBack] opens it again when the feature is switched back on or the project is next opened. */
    fun close(comeBack: Boolean = false) {
        val window = window ?: return
        readProportions()
        LastPanel.getInstance().save(state, window.bounds)
        // First, because closing the window ends in here again.
        this.window = null
        proportions = null
        strip = null
        try {
            state = state.copy(open = false)
            sendHome()
        } finally {
            if (comeBack) state = state.copy(open = true)
            packed = false
            window.close()
        }
    }

    /** The user closed the window. */
    private fun windowClosing() = close()

    /** Something else closed it. By now the IDE has hidden its tool windows and taken their buttons away. */
    private fun windowGone() {
        if (window == null) return
        window = null
        proportions = null
        strip = null
        if (project.isDisposed || packed) return
        state = state.copy(open = false)
        sendHome()
    }

    /**
     * Sends the tool windows home before the project is saved. So the IDE's own file never says they are in the panel,
     * and they are in the right place even if the plugin is gone the next time.
     */
    private fun packUp() {
        val window = window ?: return
        readProportions()
        LastPanel.getInstance().save(state, window.bounds)
        packed = true
        arrange(state.copy(open = false))
        // Closing can still be called off, if the project can't be saved.
        ApplicationManager.getApplication().invokeLater({
            if (packed && isOpen) {
                packed = false
                settle()
            }
        }, ModalityState.nonModal(), project.disposed)
    }

    private fun sendHome() {
        arrange(state)
        state = state.withoutOldHomes()
        tools = null
        before = emptyMap()
    }

    /** With no panel, nothing should be in it. */
    private fun sendStraysHome() {
        val tools = ToolWindows(ToolWindowManager.getInstance(project) as? ToolWindowManagerImpl ?: return)
        val strays = tools.places().filterValues { it.inPanel }
        if (strays.isEmpty()) return
        val known = state.homes.ifEmpty { strays.keys.mapNotNull(formerHomes::get) }
        arranging { tools.arrange(state.copy(open = false, homes = known).wanted(strays)) }
    }

    // Tabs

    fun select(index: Int) {
        if (index !in state.tabs.indices || index == state.selected) return
        change { it.copy(selected = index) }
        focusTab()
    }

    fun selectNext(step: Int) {
        if (state.tabs.size > 1) select(Math.floorMod(state.selected + step, state.tabs.size))
    }

    fun addTab() {
        change { it.withNewTab() }
        focusTab()
    }

    fun rename(index: Int, name: String) {
        if (name.isNotBlank()) change { it.updateTab(index) { tab -> tab.copy(name = name.trim()) } }
    }

    fun renameSelected() {
        strip?.rename(state.selected)
    }

    fun moveTab(from: Int, to: Int) = change { it.withTabMoved(from, to) }

    /** Closing the last one closes the panel. */
    fun closeTab(index: Int) {
        if (index !in state.tabs.indices) return
        change { it.withoutTab(index) }
        if (state.tabs.isEmpty()) close() else focusTab()
    }

    // Tool windows

    fun isInPanel(id: String): Boolean = isOpen && state.holds(id)

    /** Shows a tool window in the selected tab, and opens the panel for it if need be. */
    fun moveIn(id: String) {
        if (!open(focus = false)) return
        change { it.withSeat(id) }
        tools?.activate(id)
    }

    /** Takes it out of every tab, and shows it where it was. */
    fun moveOut(id: String) {
        val tools = tools ?: return
        change { it.withoutSeats(id) }
        tools.activate(id)
    }

    // Keeping up

    private fun change(update: (PanelState) -> PanelState) {
        if (!isOpen) return
        readProportions()
        state = update(state)
        settle()
    }

    private fun settle() {
        val tools = tools ?: return
        val now = tools.places()
        state = state.withHomes(before, now)
        arrange(state)
        state = state.withoutOldHomes()
        before = tools.places()
        shape = null
        updateProportions()
        strip?.update(state)
        window?.centre?.explain(state)
    }

    private fun arrange(state: PanelState) {
        val tools = tools ?: return
        state.homes.associateByTo(formerHomes) { it.id }
        arranging { tools.arrange(state.wanted(tools.places())) }
        tools.restoreMainSizes()
    }

    private fun arranging(action: () -> Unit) {
        arranging = true
        try {
            action()
        } finally {
            arranging = false
        }
    }

    private fun sync() {
        val tools = tools ?: return sendStraysHome()
        if (packed) return
        val hidden = tools.hiddenByHideAll
        val change = when {
            replaced -> Change.REPLACED
            hidden != null && hidden !== hiddenByHideAll -> Change.ALL_HIDDEN
            else -> Change.MOVED
        }
        hiddenByHideAll = hidden
        replaced = false
        readProportions()
        val absorbed = state.absorb(before, tools.places(), change)
        val wantsFocus = absorbed.opened?.let(tools::wantsFocus) == true
        state = absorbed.state
        settle()
        if (wantsFocus) tools.activate(absorbed.opened!!)
    }

    private fun syncSoon() {
        if (syncPending) return
        syncPending = true
        // Not now. The IDE tells its listeners in the middle of what it's doing.
        ApplicationManager.getApplication().invokeLater({
            syncPending = false
            sync()
        }, ModalityState.nonModal(), project.disposed)
    }

    /** Either the user dragged a divider, or the window changed and the tab's proportions have to be set again. */
    private fun updateProportions() {
        val proportions = proportions ?: return
        val now = proportions.shape()
        if (now == shape) {
            readProportions()
        } else {
            state.current?.let { proportions.set(it.shares) }
            shape = proportions.shape()
        }
    }

    private fun readProportions() {
        val proportions = proportions ?: return
        if (packed || proportions.shape() != shape) return
        state = state.updateTab(state.selected) { it.copy(shares = proportions.read(it.shares)) }
    }

    /** After a tab was chosen in the panel, the focus shouldn't be left on something that is no longer there. */
    private fun focusTab() {
        val window = window?.takeIf { it.isActive } ?: return
        val shown = before.filterValues { it.inPanel && it.visible }.keys
        if (tools?.activeId in shown) return
        val first = state.current?.seats?.firstOrNull { it.id in shown }
        if (first != null) tools?.activate(first.id) else window.centre.requestFocusInWindow()
    }

    private inner class Listener : ToolWindowManagerListener {
        override fun stateChanged(toolWindowManager: ToolWindowManager, toolWindow: ToolWindow, changeType: ToolWindowManagerEventType) {
            if (changeType == ToolWindowManagerEventType.MovedOrResized) resized(toolWindow) else changed(changeType)
        }

        override fun stateChanged(toolWindowManager: ToolWindowManager, changeType: ToolWindowManagerEventType) = changed(changeType)
        override fun toolWindowsRegistered(ids: List<String>, toolWindowManager: ToolWindowManager) = changed(null)
        override fun toolWindowUnregistered(id: String, toolWindow: ToolWindow) = changed(null)

        private fun changed(type: ToolWindowManagerEventType?) {
            if (arranging || packed) return
            if (type == ToolWindowManagerEventType.SetLayout) replaced = true
            syncSoon()
        }

        private fun resized(toolWindow: ToolWindow) {
            val tools = tools ?: return
            if (tools.places()[toolWindow.id]?.inPanel == true) {
                tools.restoreSizes(state.home(toolWindow.id) ?: Home(toolWindow.id))
                if (!arranging && !packed) updateProportions()
            } else if (!arranging) {
                tools.rememberMainSizes()
            }
        }
    }

    override fun dispose() {
        // Unloading the plugin has closed it by now, and closing the project has as well.
        if (!project.isDisposed) close(comeBack = true)
    }

    companion object {
        fun getInstance(project: Project): ControlPanel = project.service()
    }
}
