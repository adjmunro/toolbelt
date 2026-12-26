package nz.adjmunro.toolbelt.gradlemodel

import com.intellij.openapi.externalSystem.service.project.manage.ExternalProjectsManager
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.replaceService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import nz.adjmunro.toolbelt.gradlemodel.testing.LinkedGradleTestCase
import nz.adjmunro.toolbelt.gradlemodel.testing.SyncedModule
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicInteger

/** When those who show the modules hear that there may be something new. */
class GradleChangesTest : LinkedGradleTestCase() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val heard = AtomicInteger()

    override fun tearDown() {
        scope.cancel()
        super.tearDown()
    }

    private fun listen() {
        scope.launch(start = CoroutineStart.UNDISPATCHED) { GradleChanges.getInstance(project).changes.collect { heard.incrementAndGet() } }
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        heard.set(0)
    }

    /** Runs what waits for the IDE to have read what it keeps of the last sync. A test project is past that from the start. */
    private fun afterOpening(action: () -> Unit) {
        val waiting = ArrayList<Runnable>()
        val real = ExternalProjectsManager.getInstance(project)
        val opening = Disposer.newDisposable(testRootDisposable)
        project.replaceService(ExternalProjectsManager::class.java, object : ExternalProjectsManager by real {
            override fun runWhenInitialized(runnable: Runnable) {
                waiting += runnable
            }
        }, opening)
        GradleChanges.getInstance(project)
        Disposer.dispose(opening)
        listen()
        action()
        waiting.forEach(Runnable::run)
    }

    fun `test what the IDE kept of the last sync, which it reads once the project is open`() {
        afterOpening { sync(SyncedModule(":", ""), isNew = false) }
        assertEquals(1, heard.get())
    }

    fun `test an IDE that kept nothing has no news`() {
        afterOpening { }
        assertEquals(0, heard.get())
    }

    fun `test a sync, whether it works or not`() {
        listen()
        sync(SyncedModule(":", ""))
        assertEquals(1, heard.getAndSet(0))
        syncAndFail()
        assertEquals(1, heard.get())
    }

    fun `test a fault of ours is logged, and neither fails the sync nor keeps the news from anyone`() {
        listen()
        val error = LoggedErrorProcessor.executeAndReturnLoggedError { tellAfter(project) { error("Broken on purpose") } }
        assertEquals("Broken on purpose", error.message)
        assertEquals(1, heard.getAndSet(0))
        // The IDE stops things this way.
        assertThrows(CancellationException::class.java) { tellAfter(project) { throw CancellationException() } }
        assertEquals(1, heard.get())
    }
}
