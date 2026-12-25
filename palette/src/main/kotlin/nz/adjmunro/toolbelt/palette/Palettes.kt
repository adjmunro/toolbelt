package nz.adjmunro.toolbelt.palette

import com.intellij.ide.actions.ActivateToolWindowAction
import com.intellij.ide.plugins.DynamicPluginListener
import com.intellij.ide.plugins.IdeaPluginDescriptor
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.ControlFlowException
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectCloseListener
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.ex.ToolWindowManagerListener
import com.intellij.openapi.wm.ex.ToolWindowManagerListener.ToolWindowManagerEventType
import com.intellij.openapi.wm.impl.ToolWindowManagerImpl
import com.intellij.util.ui.UIUtil
import com.intellij.openapi.wm.impl.DesktopLayout
import kotlinx.coroutines.CancellationException
import org.jetbrains.annotations.TestOnly
import java.awt.Component
import java.awt.Rectangle
import java.beans.PropertyChangeListener
import javax.swing.JFrame

/**
 * A project's palettes. EDT only.
 *
 * [PaletteState] says what they should look like. After any change, whoever made it, [settle] makes the windows and the
 * IDE match. What the user does with a shortcut or a menu of the IDE comes in through [absorb] first. A second round
 * finds nothing to do, so the two can't chase each other.
 */
@Service(Service.Level.PROJECT)
internal class Palettes(private val project: Project) : Disposable {
    private class Open(val window: PaletteWindow, val view: PaletteView)

    private val store = PaletteStore.getInstance(project)
    private val windows = LinkedHashMap<Int, Open>()

    /** Null in an IDE without the usual tool windows, such as a remote one. */
    private val tools: ToolWindows? get() = manager?.let(::ToolWindows)
    private val manager: ToolWindowManagerImpl? get() = ToolWindowManager.getInstance(project) as? ToolWindowManagerImpl

    /** Where everything was when we last looked. */
    private var before: Map<String, Place> = emptyMap()

    /** Kept while the project is open, for a tool window that an old layout puts back in a palette that has closed. */
    private val formerHomes = HashMap<String, Home>()
    private var hiddenByHideAll: DesktopLayout? = null

    private val titles = HashMap<String, Presentation>()
    private val titleListener = PropertyChangeListener { event ->
        if (event.propertyName == Presentation.PROP_TEXT) for ((id, open) in windows) state.palette(id)?.let(open.view::updateStrip)
    }

    private var arranging = false
    private var syncPending = false
    private var replaced = false

    /** Between "about to save and close the project" and its end. */
    private var packed = false

    /** A later IDE doesn't have what this needs. Nothing is tried again until the feature is switched off and on. */
    private var broken = false

    val dragging = Dragging(this)

    @TestOnly
    var factory: PaletteWindow.Factory = FramePaletteWindow

    /** A test has a project to itself. */
    @TestOnly
    fun forget() {
        formerHomes.clear()
        before = emptyMap()
    }

    var state: PaletteState
        get() = store.state
        private set(value) {
            store.save(value)
            // Not when the last one closes. The next project should get what was there before.
            if (value.open.isNotEmpty()) LastPalettes.getInstance().save(value.open)
        }

    init {
        PaletteFeature.onToggle(this) { enabled ->
            UIUtil.invokeLaterIfNeeded {
                if (project.isDisposed) return@invokeLaterIfNeeded
                if (enabled) restore() else guarded { putAway() }
                broken = broken && enabled
            }
        }
        val app = ApplicationManager.getApplication().messageBus.connect(this)
        app.subscribe(DynamicPluginListener.TOPIC, object : DynamicPluginListener {
            override fun beforePluginUnload(pluginDescriptor: IdeaPluginDescriptor, isUpdate: Boolean) = beforeUnload(pluginDescriptor)
        })
        app.subscribe(ProjectCloseListener.TOPIC, object : ProjectCloseListener {
            override fun projectClosingBeforeSave(project: Project) {
                if (project === this@Palettes.project) guarded { packUp() }
            }
        })
        project.messageBus.connect(this).subscribe(ToolWindowManagerListener.TOPIC, Listener())
        dragging.listen(this)
    }

    // Opening and closing

    /** When the project opens, or the feature is switched on. */
    fun restore() = guarded {
        val tools = tools
        if (!PaletteFeature.isEnabled || windows.isNotEmpty() || tools == null) return@guarded
        // The homes on record are for tool windows that are still in a palette, as after a crash. The others may have been
        // moved since, while palettes were switched off.
        val places = tools.places()
        state = state.repaired().let { it.copy(homes = it.homes.filter { home -> places[home.id]?.inPalette == true }) }
        // Then the IDE's layout says that they are in a palette, and as there is none yet, it has put them in the main
        // window. They would be left behind there if the palette turned up now.
        sendStraysHome()
        before = tools.places()
        if (state.open.isNotEmpty()) settle(focus = false)
    }

    /** With nothing else to show, a project that never had a palette starts from the last ones used anywhere. */
    fun open() {
        val last = LastPalettes.getInstance().state.palettes
        change { if (it.palettes.isEmpty() && last.isNotEmpty()) PaletteState(last).repaired() else it.withNewPalette() }
        state.recent.firstOrNull()?.let(::focus)
    }

    fun reopen(palette: Int) {
        val open = windows[palette]
        if (open != null) return toFront(open.window.frame)
        change { it.update(palette) { p -> p.copy(open = true) }.withUsed(palette) }
        state.palette(palette)?.let(::focus)
    }

    fun close(palette: Int) = change { it.withClosed(palette) }

    private fun closing(palette: Int) {
        if (palette !in windows) return
        // If the project closes, everything is home already.
        if (broken || packed || project.isDisposed) Disposer.dispose(windows.remove(palette)!!.view) else close(palette)
    }

    fun beforeUnload(plugin: IdeaPluginDescriptor) {
        if (plugin.pluginClassLoader === Palettes::class.java.classLoader) guarded { putAway() }
    }

    /** The feature or the plugin goes. What is open comes back with it. */
    private fun putAway() {
        if (windows.isEmpty()) return
        rememberBounds()
        val state = state
        this.state = state.copy(palettes = emptyList())
        settle()
        store.save(state.copy(homes = emptyList()))
    }

    /**
     * Sends the tool windows home before the project is saved. So the IDE's own file never says they are in a palette,
     * and they are in the right place even if the plugin is gone the next time.
     */
    private fun packUp() {
        if (windows.isEmpty()) return
        rememberBounds()
        packed = true
        tools?.let { arranging { it.arrange(state.copy(palettes = emptyList()).wanted(it.places(), ::lastHome)) } }
        // Closing can still be called off, if the project can't be saved.
        ApplicationManager.getApplication().invokeLater({
            if (packed) {
                packed = false
                guarded { settle() }
            }
        }, ModalityState.nonModal(), project.disposed)
    }

    /** With no palette, nothing should be in one. */
    private fun sendStraysHome() {
        val tools = tools ?: return
        val strays = tools.places().filterValues { it.inPalette }
        if (strays.isEmpty()) return
        arranging { tools.arrange(state.copy(palettes = emptyList()).wanted(strays, ::lastHome)) }
    }

    /** For one that a layout has put in a palette it doesn't belong to: where it was before that, as far as we know. */
    private fun lastHome(id: String): Home =
        before[id]?.takeIf { !it.inPalette }?.home ?: formerHomes[id] ?: tools?.defaultHome(id) ?: Home(id)

    /**
     * For everything that touches the IDE. All of it rests on internals that a later version may have changed, and then it
     * can't work at all. Any other mistake costs only what was being done.
     */
    fun guarded(action: () -> Unit) {
        if (broken) return
        val old = state
        try {
            action()
        } catch (e: LinkageError) {
            giveUp(old, e)
        } catch (e: Exception) {
            if (e is ControlFlowException || e is CancellationException) throw e
            state = old
            runCatching { settle() }
            logger<Palettes>().error("Something went wrong with the palettes", e)
        }
    }

    private fun giveUp(old: PaletteState, error: LinkageError) {
        broken = true
        logger<Palettes>().warn("Palettes don't work in this IDE", error)
        // This can be in the middle of a mouse event, which is no place to move tool windows.
        ApplicationManager.getApplication().invokeLater({
            runCatching { putAway() }
            for (open in windows.values.toList()) runCatching { open.window.close() }
            windows.clear()
            store.save(PaletteState(old.palettes.map { it.copy(open = false) }))
            NotificationGroupManager.getInstance().getNotificationGroup("Toolbelt palettes")
                .createNotification("Palettes can't open in this version of the IDE", NotificationType.WARNING)
                .notify(project)
        }, ModalityState.nonModal(), project.disposed)
    }

    // What the user can do

    fun select(tab: Int) {
        if (state.paletteOf(tab)?.front?.id == tab) return
        change { it.withFront(tab) }
        state.paletteOf(tab)?.let(::focusIfActive)
    }

    /** Takes it from the palette that shows it now. */
    fun bringHere(tab: Int, toolWindow: String) {
        change { it.withFront(tab) }
        tools?.activate(toolWindow)
    }

    /** In the palette that is in front, or the one used last. */
    fun selectNext(step: Int) {
        val palette = current ?: return
        select(palette.tabs[Math.floorMod(palette.selected + step, palette.tabs.size)].id)
    }

    val current: Palette? get() = windows.entries.firstOrNull { it.value.window.frame.isActive }?.let { state.palette(it.key) } ?: state.recent.firstOrNull()

    fun addTab(palette: Int) {
        change { it.withNewTab(palette) }
        state.palette(palette)?.let(::focusIfActive)
    }

    /** Closing the last one closes the palette, and keeps it to be opened again. */
    fun closeTab(tab: Int) {
        val palette = state.paletteOf(tab) ?: return
        if (palette.tabs.size == 1) return close(palette.id)
        change { it.withoutTab(tab) }
        state.palette(palette.id)?.let(::focusIfActive)
    }

    fun rename(tab: Int) {
        val palette = state.paletteOf(tab) ?: return
        val name = Messages.showInputDialog(
            windows[palette.id]?.view ?: return, "Name, or nothing to go by its tool windows:", "Rename Tab", null, state.tab(tab)?.name, null,
        ) ?: return
        change { it.withName(tab, name) }
    }

    fun moveTab(tab: Int, step: Int) {
        val palette = state.paletteOf(tab) ?: return
        val to = palette.tabs.indexOfFirst { it.id == tab } + step
        // The place is counted with the tab still in the strip.
        if (to in palette.tabs.indices) change { it.drop(Cargo.Tab(tab), Target.Strip(palette.id, if (step > 0) to + 1 else to)) }
    }

    fun isInPalette(toolWindow: String): Boolean = state.holds(toolWindow)

    fun moveIn(toolWindow: String) {
        change { it.withToolWindow(toolWindow) }
        if (!broken) tools?.activate(toolWindow)
    }

    /** Takes it out of every tab, and shows it where it was. */
    fun moveOut(toolWindow: String) = drop(Cargo.ToolWindow(toolWindow), Target.Main())

    /** [bounds] is the place on the screen for the palette that it ends up in, if that changes. */
    fun drop(cargo: Cargo, target: Target, bounds: Rectangle? = null) {
        val moving = state.shown(cargo)
        if (target is Target.Main && target.side != null && !state.isSeveral(cargo)) {
            // It gets a new home, at the end of that side.
            state = state.copy(homes = state.homes.map { if (it.id in moving) it.dockedAt(target.side, target.split) else it })
        }
        // If it is all its palette has, that one moves.
        val whole = if (state.isAll(cargo)) state.source(cargo) else null
        change { it.drop(cargo, target) }
        if (broken) return
        if (target is Target.Main) {
            moving.forEach { tools?.activate(it) }
            return
        }
        val palette = when {
            target is Target.Edge -> state.paletteOf(target.tab)
            target is Target.Strip -> state.palette(target.palette)
            whole != null -> state.palette(whole.id)
            else -> state.recent.firstOrNull()
        } ?: return
        val frame = frame(palette.id) ?: return
        if (bounds != null) {
            frame.bounds = bounds
            frame.validate()
        }
        // The window that had the focus may be gone.
        if (moving.isEmpty()) toFront(frame) else tools?.activate(moving.first())
    }

    /** Makes a palette of a window that the IDE floats, and says which tab it got. */
    fun adopt(toolWindow: String, bounds: Rectangle): Int {
        rememberBounds()
        state = state.withPaletteFor(toolWindow, bounds)
        return state.recent.first().front!!.id
    }

    // Keeping up

    private fun change(focus: Boolean = true, update: (PaletteState) -> PaletteState) = guarded {
        rememberBounds()
        state = update(state)
        settle(focus)
    }

    private fun rememberBounds() {
        for ((id, open) in windows) {
            if (open.window.frame.isShowing) state = state.update(id) { it.copy(bounds = Bounds(open.window.frame.bounds)) }
        }
    }

    private fun settle(focus: Boolean = true) {
        val manager = manager ?: return
        val tools = ToolWindows(manager)
        val old = windows.keys.toSet()
        if (old.isEmpty()) hiddenByHideAll = tools.hiddenByHideAll
        val now = tools.places()
        state = state.withHomes(before, now)
        state.homes.associateByTo(formerHomes) { it.id }
        val open = state.open
        for (palette in open) windows.getOrPut(palette.id) { newWindow(palette.id, manager) }
        for ((id, open) in windows) if (id !in old) state.palette(id)!!.let { open.window.show(open.view, open.view.strip, it.bounds?.toRectangle(), focus) }

        val losing = windows.flatMapTo(mutableSetOf()) { (id, open) -> open.view.losing(state.palette(id)?.takeIf { it.open }) }
        arranging {
            tools.arrange(state.wanted(now, ::lastHome), losing) {
                for ((id, open) in windows) open.view.removeOutdated(state.palette(id)?.takeIf { it.open })
                for (palette in open) windows.getValue(palette.id).view.update(palette, state::cellFor)
            }
        }
        for (id in windows.keys - open.map { it.id }.toSet()) {
            val gone = windows.remove(id)!!
            gone.window.close()
            Disposer.dispose(gone.view)
        }
        state = state.withoutOldHomes()
        before = tools.places()
        watchTitles(open.flatMap { palette -> palette.tabs.flatMap { it.root.cells } }.mapTo(mutableSetOf()) { it.id })
    }

    /** Tool windows can be renamed, and unnamed tabs go by them. The IDE only tells the action that opens the tool window. */
    private fun watchTitles(ids: Set<String>) {
        for (id in titles.keys - ids) titles.remove(id)?.removePropertyChangeListener(titleListener)
        for (id in ids - titles.keys) {
            val action = ActionManager.getInstance().getAction(ActivateToolWindowAction.Manager.getActionIdForToolWindow(id)) ?: continue
            titles[id] = action.templatePresentation.also { it.addPropertyChangeListener(titleListener) }
        }
    }

    private fun newWindow(palette: Int, manager: ToolWindowManagerImpl): Open {
        val window = factory.create(project) { closing(palette) }
        val view = PaletteView(window.frame, manager, StripActions(palette), ViewOwner())
        return Open(window, view)
    }

    private fun arranging(action: () -> Unit) {
        arranging = true
        try {
            action()
        } finally {
            arranging = false
        }
    }

    private fun sync() = guarded {
        val tools = tools ?: return@guarded
        if (packed) return@guarded
        if (windows.isEmpty()) {
            replaced = false
            sendStraysHome()
            before = tools.places()
            return@guarded
        }
        val absorbed = state.absorb(before, tools.places(), whatChanged(tools))
        val wantsFocus = absorbed.opened?.let(tools::wantsFocus) == true
        state = absorbed.state
        settle()
        if (wantsFocus) tools.activate(absorbed.opened)
    }

    private fun whatChanged(tools: ToolWindows): Change {
        val last = hiddenByHideAll
        val hidden = tools.hiddenByHideAll
        val hiddenAgain = hidden != null && hidden !== last
        hiddenByHideAll = hidden
        // The action brings everything back once there is nothing left to hide. But it always finds the tool windows in a
        // palette, so with only those on show it is up to us.
        if (hiddenAgain && last != null && before.values.none { it.visible && !it.inPalette && !it.floats }) {
            arranging { tools.undoHideAll(last) }
            hiddenByHideAll = null
            replaced = true
        }
        return when {
            replaced -> Change.REPLACED.also { replaced = false }
            hiddenAgain -> Change.ALL_HIDDEN
            else -> Change.MOVED
        }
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

    private fun focusIfActive(palette: Palette) {
        if (windows[palette.id]?.window?.frame?.isActive == true) focus(palette)
    }

    /** After a tab was chosen, the focus shouldn't be left on something that is no longer there. */
    private fun focus(palette: Palette) {
        val view = windows[palette.id]?.view ?: return
        val shown = view.front?.cells?.values?.filter { it.isVisible && it.isHere }?.map { it.id }.orEmpty()
        when {
            shown.isEmpty() -> view.focusHint()
            tools?.activeId !in shown -> tools?.activate(shown.first())
        }
    }

    private fun toFront(frame: JFrame) {
        if (frame.extendedState and JFrame.ICONIFIED != 0) frame.extendedState = JFrame.NORMAL
        frame.toFront()
        frame.requestFocus()
    }

    // For dragging

    fun frame(palette: Int): JFrame? = windows[palette]?.window?.frame
    fun view(palette: Int): PaletteView? = windows[palette]?.view
    fun paletteIn(frame: Component?): Int? = windows.entries.firstOrNull { it.value.window.frame === frame }?.key
    fun toolWindow(id: String) = tools?.toolWindow(id)
    val toolWindowIds: Set<String> get() = manager?.toolWindowIdSet.orEmpty()
    val isActive: Boolean get() = PaletteFeature.isEnabled && manager != null && !packed && !broken
    val dockBounds: Rectangle? get() = tools?.dockBounds

    /** What the only tool window in [cargo] would take up in the main window, on that side or in its old place. */
    fun dockArea(cargo: Cargo, side: Side?, split: Boolean): Rectangle {
        val home = state.contents(cargo).firstOrNull()?.let(state::home) ?: Home()
        return tools!!.dockArea(if (side == null) home else home.dockedAt(side, split))
    }

    val ideProject: Project get() = project

    fun title(toolWindow: String): String = tools?.toolWindow(toolWindow)?.stripeTitle ?: toolWindow

    private inner class ViewOwner : PaletteView.Owner {
        override fun shareChanged(tab: Int, path: List<Int>, share: Float) {
            if (!arranging) state = state.withRoot(tab) { it.withShare(path, share) }
        }

        override fun bringHere(tab: Int, toolWindow: String) = this@Palettes.bringHere(tab, toolWindow)

        override fun title(toolWindow: String): String = this@Palettes.title(toolWindow)
    }

    private inner class StripActions(private val palette: Int) : TabStrip.Actions {
        override fun select(tab: Int) = this@Palettes.select(tab)
        override fun close(tab: Int) = closeTab(tab)
        override fun rename(tab: Int) = this@Palettes.rename(tab)
        override fun add() = addTab(palette)

        override fun showMenu(tab: Int, component: Component, x: Int, y: Int) {
            // The actions are about the front tab.
            this@Palettes.select(tab)
            val group = ActionManager.getInstance().getAction("Toolbelt.Palette.Tabs") as? ActionGroup ?: return
            ActionManager.getInstance().createActionPopupMenu(ActionPlaces.POPUP, group).component.show(component, x, y)
        }

        override fun zoom() {
            val frame = frame(palette) ?: return
            frame.extendedState = if (frame.extendedState and JFrame.MAXIMIZED_BOTH != 0) JFrame.NORMAL else JFrame.MAXIMIZED_BOTH
        }
    }

    private inner class Listener : ToolWindowManagerListener {
        override fun stateChanged(toolWindowManager: ToolWindowManager, toolWindow: ToolWindow, changeType: ToolWindowManagerEventType) = changed(changeType)
        override fun stateChanged(toolWindowManager: ToolWindowManager, changeType: ToolWindowManagerEventType) = changed(changeType)
        override fun toolWindowsRegistered(ids: List<String>, toolWindowManager: ToolWindowManager) = changed(null)
        override fun toolWindowUnregistered(id: String, toolWindow: ToolWindow) = changed(null)

        private fun changed(type: ToolWindowManagerEventType?) {
            if (arranging || packed || type == ToolWindowManagerEventType.MovedOrResized) return
            if (type == ToolWindowManagerEventType.SetLayout) replaced = true
            syncSoon()
        }
    }

    override fun dispose() {
        // Unloading the plugin has put them away by now, and closing the project has closed them.
        if (!project.isDisposed) guarded { putAway() }
        watchTitles(emptySet())
    }

    companion object {
        fun getInstance(project: Project): Palettes = project.service()
    }
}
