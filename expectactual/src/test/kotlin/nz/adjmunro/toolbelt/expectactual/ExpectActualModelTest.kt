package nz.adjmunro.toolbelt.expectactual

import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.externalSystem.service.project.manage.ProjectDataImportListener
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.ex.temp.TempFileSystem
import com.intellij.testFramework.DumbModeTestUtils
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.runInEdtAndWait
import nz.adjmunro.toolbelt.expectactual.ExpectActualState.Phase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

class ExpectActualModelTest : KmpTestCase() {
    private lateinit var model: ExpectActualModel

    override fun setUp() {
        super.setUp()
        model = ExpectActualModel(project, testRootDisposable)
    }

    fun `test an edit to an actual's file updates the expect`() {
        addFile("shared/iosMain/a/A.kt", "package a\nexpect fun one()\nexpect fun two()")
        val actual = addFile("shared/iosArm64Main/a/A.arm.kt", "package a\nactual fun one() {}")
        assertRows("one(): iosArm64=PRESENT, iosSimulatorArm64=MISSING", "two(): iosArm64=MISSING, iosSimulatorArm64=MISSING")

        edit(actual) { "package a\nactual fun two() {}" }

        assertRows("one(): iosArm64=MISSING, iosSimulatorArm64=MISSING", "two(): iosArm64=PRESENT, iosSimulatorArm64=MISSING")
    }

    fun `test a cancelled scan stays cancelled until Refresh`() {
        val expect = addFile("shared/iosMain/a/A.kt", "package a\nexpect fun one()")
        var cancel = true
        // What withBackgroundProgress throws when the user stops the progress bar.
        model = ExpectActualModel(project, testRootDisposable, object : ExpectScanner(project) {
            override suspend fun filesWithExpects() = if (cancel) throw CancellationException() else super.filesWithExpects()
        })
        update()
        assertEquals(Phase.CANCELLED, model.state.value.phase)

        cancel = false
        edit(expect) { "$it\nexpect fun two()" }
        update()
        assertEquals("an edit does not start it again", Phase.CANCELLED, model.state.value.phase)

        model.refresh()
        assertRows("one(): iosArm64=MISSING, iosSimulatorArm64=MISSING", "two(): iosArm64=MISSING, iosSimulatorArm64=MISSING")
    }

    fun `test new, renamed and deleted files`() {
        val expect = addFile("shared/iosMain/a/A.kt", "package a\nexpect fun one()")
        assertRows("one(): iosArm64=MISSING, iosSimulatorArm64=MISSING")

        val actual = addFile("shared/iosArm64Main/a/A.arm.kt", "package a\nactual fun one() {}")
        assertRows("one(): iosArm64=PRESENT, iosSimulatorArm64=MISSING")

        write { actual.delete(this) }
        assertRows("one(): iosArm64=MISSING, iosSimulatorArm64=MISSING")

        write { expect.rename(this, "B.kt") }
        assertRows("one(): iosArm64=MISSING, iosSimulatorArm64=MISSING")
        assertTrue(model.state.value.rows.single().path.endsWith("/B.kt"))

        write { expect.delete(this) }
        assertRows()
    }

    fun `test a build's folders do not start a scan, but a source folder does`() {
        addFile("shared/iosMain/a/A.kt", "package a\nexpect fun one()")
        val actual = addFile("shared/iosArm64Main/b/A.arm.kt", "package a\nactual fun one() {}")
        assertRows("one(): iosArm64=PRESENT, iosSimulatorArm64=MISSING")
        val root = TempFileSystem.getInstance().findFileByPath("/")!!

        write { VfsUtil.createDirectoryIfMissing(root, "shared/build/classes/${System.nanoTime()}").createChildDirectory(this, "x").delete(this) }
        write { VfsUtil.createDirectoryIfMissing(root, "shared/src/iosMain/kotlin/empty") }
        assertFalse("nothing to do", scans { update() })

        write { actual.parent.delete(this) }
        assertTrue(scans { assertRows("one(): iosArm64=MISSING, iosSimulatorArm64=MISSING") })
    }

    /** Whether a full scan ran. It is the only thing that publishes SCANNING. */
    private fun scans(action: () -> Unit): Boolean {
        val phases = CopyOnWriteArrayList<Phase>()
        val job = CoroutineScope(Dispatchers.Unconfined).launch { model.state.collect { phases += it.phase } }
        action()
        job.cancel()
        return Phase.SCANNING in phases
    }

    fun `test lines above a declaration move it`() {
        val expect = addFile("shared/iosMain/a/A.kt", "package a\nexpect fun one()")
        update()
        assertEquals(2, model.state.value.rows.single().line)

        edit(expect) { it.replace("package a\n", "package a\n\n\n") }
        update()

        assertEquals(4, model.state.value.rows.single().line)
    }

    fun `test a sync keeps the old rows and says it is waiting`() {
        addFile("shared/iosMain/a/A.kt", "package a\nexpect fun one()")
        update()
        val sync = project.messageBus.syncPublisher(ProjectDataImportListener.TOPIC)

        sync.onImportStarted(project.basePath)
        addFile("shared/iosMain/a/B.kt", "package a\nexpect fun two()")
        update()
        assertEquals(Phase.SYNCING, model.state.value.phase)
        assertEquals(1, model.state.value.rows.size)

        sync.onImportFinished(project.basePath)
        assertRows("one(): iosArm64=MISSING, iosSimulatorArm64=MISSING", "two(): iosArm64=MISSING, iosSimulatorArm64=MISSING")
    }

    fun `test dumb mode reports indexing, not missing actuals, then loads by itself`() = timeoutRunBlocking(1.minutes) {
        addFile("shared/iosMain/a/A.kt", "package a\nexpect fun one()")
        lateinit var job: kotlinx.coroutines.Job
        val token = DumbModeTestUtils.startEternalDumbModeTask(project)
        try {
            job = CoroutineScope(Dispatchers.Default).launch { model.run() }
            val state = model.state.first { it.phase == Phase.INDEXING }
            assertEmpty(state.rows)
        } finally {
            DumbModeTestUtils.endEternalDumbModeTaskAndWaitForSmartMode(project, token)
        }
        assertEquals(1, model.state.first { it.phase == Phase.READY }.rows.size)
        job.cancelAndJoin()
    }

    fun `test edits made while hidden show up on return, and a visible window refreshes by itself`() = timeoutRunBlocking(1.minutes) {
        addFile("shared/iosMain/a/A.kt", "package a\nexpect fun one()")
        val shown = CoroutineScope(Dispatchers.Default).launch { model.run() }
        model.state.first { it.phase == Phase.READY && it.rows.size == 1 }
        shown.cancelAndJoin()

        val actual = addFile("shared/iosArm64Main/a/A.arm.kt", "package a\nactual fun one() {}")
        kotlinx.coroutines.delay(1.seconds)
        assertEquals("nothing runs while hidden", 2, model.state.value.rows.single().missingTargets.size)

        val again = CoroutineScope(Dispatchers.Default).launch { model.run() }
        model.state.first { it.rows.single().missingTargets.size == 1 }
        edit(actual) { "package a" }
        model.state.first { it.rows.single().missingTargets.size == 2 }
        again.cancelAndJoin()
    }

    fun `test a few hundred expects load quickly and an edit does not rescan them`() {
        val files = 100
        val perFile = 4
        for (i in 0 until files) {
            val functions = (0 until perFile - 1).joinToString("\n") { "expect fun f${i}_$it(x: Int = 1): String" }
            addFile("shared/commonMain/p$i/File$i.kt", "package p$i\n$functions\nexpect class C$i { fun m(): Int }", wait = false)
            for (target in listOf("ios", "jvm", "android")) {
                val actuals = (0 until perFile - 1).joinToString("\n") { "actual fun f${i}_$it(x: Int): String = \"\"" }
                addFile("shared/${target}Main/p$i/File$i.$target.kt", "package p$i\n$actuals\nactual class C$i { actual fun m() = 1 }", wait = false)
            }
        }
        com.intellij.testFramework.IndexingTestUtil.waitUntilIndexesAreReady(project)

        val full = measureTime { update() }
        assertEquals(files * perFile, model.state.value.rows.size)
        assertEquals(0, model.state.value.rows.count { it.isMissing })
        // The best of three, since a garbage collection can hit any one of them.
        val one = listOf(5, 6, 7).minOf { i ->
            edit(findFile("shared/jvmMain/p$i/File$i.jvm.kt")!!) { it.replace("actual fun f${i}_1(x: Int): String = \"\"", "") }
            measureTime { update() }
        }

        assertEquals(listOf(5, 6, 7).map { "f${it}_1(x: Int = 1): String" }, model.state.value.rows.filter { it.isMissing }.map { it.label })
        println("${files * perFile} expects, 3 actuals each: first load $full, after an edit $one")
        assertTrue("first load took $full", full < 60.seconds)
        assertTrue("an edit took $one, the first load $full", one < full / 4)
    }

    private fun write(action: () -> Unit) = runInEdtAndWait { WriteAction.run<Throwable> { action() } }

    private fun update() = timeoutRunBlocking(1.minutes) { model.update() }

    private fun assertRows(vararg expected: String) {
        update()
        assertEquals(Phase.READY, model.state.value.phase)
        assertEquals(expected.joinToString("\n"), model.state.value.rows.joinToString("\n") { "${it.label}: ${it.summary()}" })
    }
}
