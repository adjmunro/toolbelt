package nz.adjmunro.toolbelt.gradlemodel

import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.PlatformTestUtil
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
