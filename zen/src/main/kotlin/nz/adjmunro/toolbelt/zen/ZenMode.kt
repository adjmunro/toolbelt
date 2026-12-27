package nz.adjmunro.toolbelt.zen

import com.intellij.configurationStore.saveSettings
import com.intellij.ide.AppLifecycleListener
import com.intellij.ide.plugins.DynamicPluginListener
import com.intellij.ide.plugins.IdeaPluginDescriptor
import com.intellij.ide.plugins.IdeaPluginDescriptorImpl
import com.intellij.ide.plugins.PluginManager
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.ide.ui.UISettings
import com.intellij.ide.ui.UISettingsListener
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
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.util.registry.RegistryValue
import com.intellij.openapi.util.registry.RegistryValueListener
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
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

    /** Whether the action has brought the tool windows back. */
    var isRevealed = false
        private set
    val isHiding: Boolean get() = isOn && !isRevealed

    /** What the user last asked for. Turning on takes a moment, because the file has to be written first. */
    @Volatile
    private var wanted = false
    val isWanted: Boolean get() = wanted
    private var applied: Bars? = null

    /** How things looked after our last change or the user's, to tell the next one of theirs by. */
    private var seen: Bars? = null
    private var changing = false

    /** Set when the plugin goes, in case the record is still being read or written then. */
    private var ended = false

    /** True while the record on disk is behind [before]. */
    @Volatile
    var isRecordStale = false
        private set
    private var session: Disposable? = null
    private var updateQueued = false
    private val settings get() = ZenSettings.getInstance().state
    val keys = ZenKeys(this)

    /** Whether double Esc would do anything. While it wouldn't, Esc goes as if zen mode weren't installed. */
    val listensForEscape: Boolean get() = ZenFeature.isEnabled && settings.doubleEscape

    // Only the last request matters, so quick clicks can't queue up.
    private val requests = Channel<Unit>(Channel.CONFLATED)
    private val changes = Channel<Unit>(Channel.CONFLATED)
    private val resumed: Job = scope.launch { guarded("resume") { resume() } }

    init {
        // For as long as this lives, not only while zen mode is on. Once, or each Esc would count twice.
        keys.listen(this)
        ZenFeature.onToggle(this) { enabled -> if (!enabled) UIUtil.invokeLaterIfNeeded { set(false) } }
        val bus = ApplicationManager.getApplication().messageBus.connect(this)
        bus.subscribe(ZenSettings.CHANGED, Runnable { UIUtil.invokeLaterIfNeeded(::update) })
        scope.launch {
            resumed.join()
            for (request in requests) guarded("switch") {
                if (withContext(Dispatchers.EDT) { wanted }) enter() else forget()
            }
        }
        scope.launch(Dispatchers.IO) {
            for (change in changes) guarded("keep its record") {
                val latest = before
                latest?.let(::write)
                if (before === latest) isRecordStale = false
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

    /**
     * For double Esc. Not at once, because the event queue's listeners hold no lock that lets them change the window.
     */
    fun switchSoon() {
        ApplicationManager.getApplication().invokeLater({ if (listensForEscape) set(!wanted) }, ModalityState.nonModal())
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
            if (ended) return@withContext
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
        try {
            withContext(Dispatchers.IO) { write(now) }
        } catch (e: Exception) {
            // Or the next click would look like asking for what is already wanted.
            withContext(NonCancellable + Dispatchers.EDT) { wanted = false }
            throw e
        }
        withContext(Dispatchers.EDT) { if (wanted) turnOn(now) }
    }

    /** Not after zen mode has been called off, or the plugin could leave a record that nobody deletes. */
    private fun write(bars: Bars) = synchronized(ZenFile) { if (wanted) ZenFile.write(bars) }

    /** The file goes only when the settings it could repair are safely on disk themselves. */
    private suspend fun forget() {
        saveSettings(ApplicationManager.getApplication())
        // Under the lock for writing, or a change that is still being written down would put the record back.
        withContext(Dispatchers.IO) { synchronized(ZenFile) { ZenFile.delete() } }
    }

    private fun turnOn(before: Bars) {
        this.before = before
        isRevealed = false
        ended = false
        val session = Disposer.newDisposable(this, "zen mode").also { session = it }
        ApplicationManager.getApplication().messageBus.connect(session)
            .subscribe(UISettingsListener.TOPIC, UISettingsListener { settingsMayHaveChanged() })
        Registry.get(DISTRACTION_FREE_MODE).addListener(object : RegistryValueListener {
            override fun afterValueChanged(value: RegistryValue) {
                // The IDE is about to save the same settings as we did. It would save the hidden ones.
                if (value.asBoolean()) set(false)
            }
        }, session)
        update()
    }

    /** What the user changes in zen mode is what they want after it too, also if the IDE stops before that. */
    private fun settingsMayHaveChanged() {
        val before = before ?: return
        val seen = seen ?: return
        val now = Bars.current()
        if (changing || now == seen) return
        this.seen = now
        this.before = before.withChanges(seen, now)
        isRecordStale = true
        changes.trySend(Unit)
    }

    private fun turnOff() {
        val before = before ?: return
        this.before = null
        isRevealed = false
        session?.let(Disposer::dispose)
        session = null
        applied?.moveTo(before)
        applied = null
        seen = null
        toolWindows().forEach { it.leave() }
    }

    /**
     * The plugin is about to go, so nothing can be left for later. That includes saving: otherwise a crash before
     * the IDE next saves its settings would bring the hidden state back, with nobody to undo it.
     */
    fun leaveForGood() {
        wanted = false
        ended = true
        val wasOn = isOn
        turnOff()
        synchronized(ZenFile) {
            // Not on, but there is a record: zen mode was just switched, or no project has been open since the start.
            val record = ZenFile.read() ?: return
            if (!wasOn) Bars.current().moveTo(record)
            ProjectManager.getInstance().openProjects.forEach { it.save() }
            ApplicationManager.getApplication().saveSettings()
            ZenFile.delete()
        }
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
        changing = true
        try {
            (applied ?: Bars.current()).moveTo(next)
        } finally {
            changing = false
        }
        applied = next
        seen = Bars.current()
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

    companion object {
        private const val DISTRACTION_FREE_MODE = "editor.distraction.free.mode"

        fun getInstance(): ZenMode = service()
    }
}

private val PLUGIN = PluginId.getId("nz.adjmunro.toolbelt")

/** Switched off or uninstalled on the Plugins page, when that needs no restart. */
internal class ZenUnloadListener : DynamicPluginListener {
    override fun beforePluginUnload(pluginDescriptor: IdeaPluginDescriptor, isUpdate: Boolean) {
        if (pluginDescriptor.pluginId == PLUGIN) ZenMode.getInstance().leaveForGood()
    }
}

/**
 * The same, when it does need one.
 *
 * Internal API: only the descriptor knows that a plugin will be deleted at the next start.
 */
internal class ZenExitListener : AppLifecycleListener {
    override fun appClosing() {
        val uninstalled = (PluginManager.getInstance().findEnabledPlugin(PLUGIN) as? IdeaPluginDescriptorImpl)?.isDeleted == true
        if (uninstalled || PluginManagerCore.isDisabled(PLUGIN)) ZenMode.getInstance().leaveForGood()
    }
}
