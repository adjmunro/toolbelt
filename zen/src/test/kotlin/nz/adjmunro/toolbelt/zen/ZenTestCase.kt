package nz.adjmunro.toolbelt.zen

import com.intellij.ide.IdeEventQueue
import com.intellij.ide.ui.UISettings
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.RegisterToolWindowTask
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowAnchor
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.WINDOW_INFO_DEFAULT_TOOL_WINDOW_PANE_ID
import com.intellij.openapi.wm.impl.DesktopLayout
import com.intellij.openapi.wm.impl.ToolWindowManagerImpl
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.testFramework.replaceService
import com.intellij.toolWindow.ToolWindowPane
import com.intellij.util.ui.UIUtil
import nz.adjmunro.toolbelt.core.ToolbeltSettings
import nz.adjmunro.toolbelt.core.testing.settleProjectSystem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.awt.AWTEvent
import java.awt.event.KeyEvent
import java.nio.file.Files
import javax.swing.JFrame
import javax.swing.JPanel
import javax.swing.SwingConstants

/**
 * Runs against the IDE's real tool window manager, not the stand-in that tests get by default, in a frame that
 * is never shown.
 */
abstract class ZenTestCase : BasePlatformTestCase() {
    private val shownAtFirst = Bars(toolbar = true, navigationBar = true, statusBar = true, buttonStrips = true, tabs = SwingConstants.TOP)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var session: Disposable
    private lateinit var before: Bars
    protected lateinit var frame: JFrame
    internal lateinit var zen: ZenMode
    protected lateinit var manager: ToolWindowManagerImpl
    private var clock = 1_000_000L

    internal val bars get() = Bars.current()
    internal val everythingHidden = Bars(toolbar = false, navigationBar = false, statusBar = false, buttonStrips = false, tabs = SwingConstants.TOP)
    internal val settings get() = ZenSettings.getInstance()

    override fun setUp() {
        // A run that was killed may have left one, and then the IDE under test starts in zen mode.
        ZenFile.path.toFile().deleteRecursively()
        super.setUp()
        settleProjectSystem(project)
        before = Bars.current()
        setBars(shownAtFirst)
        project.getService(ZenToolWindows::class.java).loadState(ZenToolWindows.Data())
        startToolWindows()
        startIde()
    }

    override fun tearDown() {
        try {
            leave()
            Disposer.dispose(session)
            scope.cancel()
            settings.loadState(ZenSettings.Data())
            ToolbeltSettings.getInstance().loadState(ToolbeltSettings.Data())
            setBars(before)
            frame.dispose()
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    private fun startToolWindows() {
        frame = JFrame()
        manager = ToolWindowManagerImpl(project, scope)
        manager.setLayoutOnInit(DesktopLayout())
        project.replaceService(ToolWindowManager::class.java, manager, testRootDisposable)
        val pane = ToolWindowPane.create(frame, WINDOW_INFO_DEFAULT_TOOL_WINDOW_PANE_ID)
        frame.contentPane.add(pane)
        val done = scope.launch {
            manager.doInit(pane, project.messageBus.connect(testRootDisposable), Job().apply { complete() }, null)
        }
        waitFor("the tool window manager") { done.isCompleted }
    }

    /** Kills the IDE and starts it again, without waiting for zen mode to find out where it was. */
    protected fun killAndRestartAtOnce() {
        Disposer.dispose(session)
        newSession()
    }

    private fun newSession() {
        session = Disposer.newDisposable()
        zen = ZenMode(scope)
        Disposer.register(session, zen)
        ApplicationManager.getApplication().replaceService(ZenMode::class.java, zen, session)
    }

    private fun startIde() {
        newSession()
        awaitResumed()
    }

    protected fun awaitResumed() {
        val resumed = scope.launch { zen.awaitResumed() }
        waitFor("zen mode to find out where it was") { resumed.isCompleted }
    }

    /** As if the IDE had been killed and started again. Settings stay as they are, because zen mode never hears of it. */
    protected fun killAndRestart() {
        // A change made in the last few milliseconds is allowed to be lost, so don't test that.
        waitFor("the record") { !zen.isRecordStale }
        Disposer.dispose(session)
        startIde()
        projectOpens()
    }

    protected fun projectOpens() {
        val done = scope.launch { ZenStartup().execute(project) }
        waitFor("the startup activity") { done.isCompleted }
        settle()
    }

    protected fun enter() {
        zen.set(true)
        waitFor("zen mode to start") { zen.isOn }
        settle()
    }

    /** Stops when the record is on disk and nothing is hidden yet. */
    protected fun enterHalfway() {
        zen.set(true)
        val deadline = System.nanoTime() + 20_000_000_000
        while (!Files.exists(ZenFile.path)) {
            assertTrue("No record", System.nanoTime() < deadline)
            UIUtil.dispatchAllInvocationEvents()
            Thread.sleep(1)
        }
        assertFalse(zen.isOn)
    }

    /** As the View menu does it. */
    protected fun userChanges(change: UISettings.() -> Unit) {
        UISettings.getInstance().change()
        UISettings.getInstance().fireUISettingsChanged()
    }

    /** Long enough for a request that should come to nothing. */
    protected fun giveItTime() = repeat(50) {
        settle()
        Thread.sleep(2)
    }

    protected fun leave() {
        zen.set(false)
        waitFor("zen mode to end") { !zen.isOn && !Files.exists(ZenFile.path) }
        settle()
    }

    protected fun toolWindow(id: String, anchor: ToolWindowAnchor, split: Boolean = false, visible: Boolean = true): ToolWindow {
        val toolWindow = manager.registerToolWindow(RegisterToolWindowTask(id = id, anchor = anchor, component = JPanel(), sideTool = split))
        if (visible) toolWindow.show()
        return toolWindow
    }

    protected fun visible(): Set<String> = manager.toolWindows.filter { it.isVisible }.mapTo(sortedSetOf()) { it.id }

    /** Tool windows that opened without the focus are dealt with at once, so only other work needs this. */
    protected fun settle() = PlatformTestUtil.dispatchAllEventsInIdeEventQueue()

    protected fun waitFor(what: String, condition: () -> Boolean) =
        PlatformTestUtil.waitWithEventsDispatching("Waited in vain for $what", condition, 20)

    protected fun send(event: AWTEvent) = IdeEventQueue.getInstance().dispatchEvent(event)

    /** Brings the tool windows back, or hides them again, through the action. */
    protected fun showOrHide() {
        val action = ActionManager.getInstance().getAction("nz.adjmunro.toolbelt.zen.Reveal")
        action.actionPerformed(TestActionEvent.createTestEvent(action))
    }

    /** Quickly one after the other, and well after anything before it. */
    protected fun doubleEscape() {
        pause()
        escape()
        escape()
    }

    protected fun escape(modifiers: Int = 0): KeyEvent {
        val pressed = key(KeyEvent.KEY_PRESSED, KeyEvent.VK_ESCAPE, ESC, modifiers)
        key(KeyEvent.KEY_TYPED, KeyEvent.VK_UNDEFINED, ESC, modifiers)
        key(KeyEvent.KEY_RELEASED, KeyEvent.VK_ESCAPE, ESC, modifiers)
        return pressed
    }

    protected fun pause() = wait(5000)

    /** On the clock that the key events carry. */
    protected fun wait(milliseconds: Int) {
        clock += milliseconds
    }

    protected fun key(id: Int, code: Int, char: Char = KeyEvent.CHAR_UNDEFINED, modifiers: Int = 0): KeyEvent {
        clock += 50
        return KeyEvent(frame.rootPane, id, clock, modifiers, code, char).also(::send)
    }

    internal fun setBars(bars: Bars) {
        val ui = UISettings.getInstance()
        ui.showNewMainToolbar = bars.toolbar
        ui.showNavigationBar = bars.navigationBar
        ui.showStatusBar = bars.statusBar
        ui.hideToolStripes = !bars.buttonStrips
        ui.editorTabPlacement = bars.tabs
        ui.fireUISettingsChanged()
        assertEquals(bars, Bars.current())
    }

    protected companion object {
        const val ESC = '\u001b'
    }
}
