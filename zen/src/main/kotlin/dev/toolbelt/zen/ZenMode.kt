package dev.toolbelt.zen

import com.intellij.configurationStore.saveSettings
import com.intellij.ide.AppLifecycleListener
import com.intellij.ide.plugins.DynamicPluginListener
import com.intellij.ide.plugins.IdeaPluginDescriptor
import com.intellij.ide.plugins.IdeaPluginDescriptorImpl
import com.intellij.ide.plugins.PluginManager
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.ide.ui.UISettings
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.util.Disposer
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Whether zen mode is on, and whether what it hides is showing for now. One for the whole IDE, because the
 * settings for the toolbar and the strips are too. [ZenToolWindows] does each project's tool windows.
 */
@Service
internal class ZenMode(scope: CoroutineScope) : Disposable {
    /** How things looked before. Not null while zen mode is on. Only the EDT writes it. */
    @Volatile
    private var before: Bars? = null
    val isOn: Boolean get() = before != null

    /** Whether double Esc or the action has brought the tool windows back. */
    var isRevealed = false
        private set
    val isHiding: Boolean get() = isOn && !isRevealed

    /** What the user last asked for. Turning on takes a moment, because the file has to be written first. */
    private var wanted = false
    private var applied: Bars? = null
    private var keys: Disposable? = null
    private var updateQueued = false
    private val settings get() = ZenSettings.getInstance().state

    // Only the last request matters, so quick clicks can't queue up.
    private val requests = Channel<Unit>(Channel.CONFLATED)
    private val resumed: Job = scope.launch { guarded("resume") { resume() } }

    init {
        ZenFeature.onToggle(this) { enabled -> if (!enabled) UIUtil.invokeLaterIfNeeded { set(false) } }
        val bus = ApplicationManager.getApplication().messageBus.connect(this)
        bus.subscribe(ZenSettings.CHANGED, Runnable { UIUtil.invokeLaterIfNeeded(::update) })
        bus.subscribe(DynamicPluginListener.TOPIC, UnloadListener(this))
        bus.subscribe(AppLifecycleListener.TOPIC, ExitListener(this))
        scope.launch {
            resumed.join()
            for (request in requests) guarded("switch") {
                if (withContext(Dispatchers.EDT) { wanted }) enter() else forget()
            }
        }
    }

    /** Waits until it is known whether zen mode was left on last time. */
    suspend fun awaitResumed() = resumed.join()

    @RequiresEdt
    fun set(on: Boolean) {
        if (on == wanted) return
        wanted = on
        if (!on) turnOff()
        requests.trySend(Unit)
    }

    @RequiresEdt
    fun toggleRevealed() {
        if (!isOn) return
        isRevealed = !isRevealed
        updateSoon()
    }

    /** The IDE stopped with zen mode on. The file still says how things looked before it, so it isn't written again. */
    private suspend fun resume() {
        val saved = withContext(Dispatchers.IO) { ZenFile.read() } ?: return
        withContext(Dispatchers.EDT) {
            wanted = ZenFeature.isEnabled
            turnOn(saved)
            if (!wanted) {
                turnOff()
                requests.trySend(Unit)
            }
        }
    }

    private suspend fun enter() {
        val now = withContext(Dispatchers.EDT) { if (isOn) null else Bars.current() } ?: return
        withContext(Dispatchers.IO) { ZenFile.write(now) }
        withContext(Dispatchers.EDT) { if (wanted) turnOn(now) }
    }

    /** The file goes only when the settings it could repair are safely on disk themselves. */
    private suspend fun forget() {
        saveSettings(ApplicationManager.getApplication())
        withContext(Dispatchers.IO) { ZenFile.delete() }
    }

    private fun turnOn(before: Bars) {
        this.before = before
        isRevealed = false
        keys = Disposer.newDisposable(this, "zen mode keys").also { ZenKeys(this).listen(it) }
        update()
    }

    private fun turnOff() {
        val before = before ?: return
        this.before = null
        isRevealed = false
        keys?.let(Disposer::dispose)
        keys = null
        applied?.moveTo(before)
        applied = null
        toolWindows().forEach { it.leave() }
    }

    /**
     * The plugin is about to go, so nothing can be left for later. That includes saving: otherwise a crash before
     * the IDE next saves its settings would bring the hidden state back, with nobody to undo it.
     */
    fun leaveForGood() {
        wanted = false
        if (!isOn) return
        turnOff()
        ProjectManager.getInstance().openProjects.forEach { it.save() }
        ApplicationManager.getApplication().saveSettings()
        ZenFile.delete()
    }

    /** Once the current event is dealt with, so that quick presses add up to one change. */
    private fun updateSoon() {
        if (updateQueued) return
        updateQueued = true
        ApplicationManager.getApplication().invokeLater({
            updateQueued = false
            update()
        }, ModalityState.nonModal())
    }

    /** Makes the windows match. Everything happens in one event, so nothing is painted half done. */
    private fun update() {
        val before = before ?: return
        val barsToo = isRevealed && settings.revealBars
        val next = Bars(
            toolbar = before.toolbar && barsToo,
            navigationBar = before.navigationBar && barsToo,
            statusBar = before.statusBar && barsToo,
            buttonStrips = before.buttonStrips && isRevealed,
            tabs = if (settings.hideTabs) UISettings.TABS_NONE else before.tabs,
        )
        (applied ?: Bars.current()).moveTo(next)
        applied = next
        toolWindows().forEach { it.update() }
    }

    private fun toolWindows(): List<ZenToolWindows> =
        ProjectManager.getInstance().openProjects.filterNot { it.isDisposed }.map { it.service<ZenToolWindows>() }

    private suspend fun guarded(what: String, action: suspend () -> Unit) {
        try {
            action()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            logger<ZenMode>().error("Zen mode couldn't $what", e)
        }
    }

    // Quitting the IDE is not leaving zen mode, so there is nothing to put back here.
    override fun dispose() = Unit

    /** Switched off or uninstalled on the Plugins page, when that needs no restart. */
    class UnloadListener(private val zen: ZenMode) : DynamicPluginListener {
        override fun beforePluginUnload(pluginDescriptor: IdeaPluginDescriptor, isUpdate: Boolean) {
            if (pluginDescriptor.pluginId == PLUGIN) zen.leaveForGood()
        }
    }

    /**
     * The same, when it does need one.
     *
     * Internal API: only the descriptor knows that a plugin will be deleted at the next start.
     */
    class ExitListener(private val zen: ZenMode) : AppLifecycleListener {
        override fun appClosing() {
            val uninstalled = (PluginManager.getInstance().findEnabledPlugin(PLUGIN) as? IdeaPluginDescriptorImpl)?.isDeleted == true
            if (uninstalled || PluginManagerCore.isDisabled(PLUGIN)) zen.leaveForGood()
        }
    }

    companion object {
        private val PLUGIN = PluginId.getId("dev.toolbelt.ide")

        fun getInstance(): ZenMode = service()
    }
}
