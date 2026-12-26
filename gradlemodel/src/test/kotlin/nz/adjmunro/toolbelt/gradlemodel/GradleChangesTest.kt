package nz.adjmunro.toolbelt.gradlemodel

import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.externalSystem.service.project.manage.ExternalProjectsManager
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.VirtualFileSystem
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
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
        assertEquals("it waits for the IDE", 1, waiting.size)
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
        for (stop in listOf(CancellationException(), ProcessCanceledException())) {
            assertThrows(stop.javaClass) { tellAfter(project) { throw stop } }
            assertEquals(1, heard.getAndSet(0))
        }
    }

    fun `test it doesn't even look at what changes while nobody listens`() {
        var looks = 0
        write("settings.gradle.kts")
        val file = file("settings.gradle.kts")
        val event = object : VFileEvent(null) {
            override fun computePath(): String = file.path
            override fun getFile(): VirtualFile = file.also { looks++ }
            override fun getFileSystem(): VirtualFileSystem = file.fileSystem
            override fun isValid(): Boolean = true
            override fun equals(other: Any?): Boolean = this === other
            override fun hashCode(): Int = 1
        }
        fun change() = runWriteAction { project.messageBus.syncPublisher(VirtualFileManager.VFS_CHANGES).after(listOf(event)) }
        GradleChanges.getInstance(project)
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        fun looksAtAChange(): Int {
            looks = 0
            change()
            return looks
        }
        // Others may look at it too.
        val byOthers = looksAtAChange()
        listen()
        assertTrue(looksAtAChange() > byOthers)
        assertEquals(1, heard.get())
        scope.cancel()
        assertEquals(byOthers, looksAtAChange())
    }
}
