package nz.adjmunro.toolbelt.verticalmap

import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.progress.runBlockingMaybeCancellable
import com.intellij.testFramework.DumbModeTestUtils
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.runInEdtAndWait
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** How the search gets on with everything else that goes on in the IDE. */
class RunningTest : VerticalMapTestCase() {
    private val loans = """
        // file: app/Data.kt
        @Dao interface LoanDao { @Query("SELECT 1") fun getAll(): Flow<Int> }
        class LoanRepository(private val dao: LoanDao) { fun <caret>getLoans() = dao.getAll() }
        // file: app/LoanViewModel.kt
        class LoanViewModel(loans: LoanRepository) : ViewModel() { val loans = loans.getLoans() }
        // file: app/LoanFragment.kt
        class LoanFragment(private val viewModel: LoanViewModel) : Fragment() { fun show() { println(viewModel.loans) } }
    """

    private val map = """
        start: app.LoanRepository.getLoans

        boxes
        ui      app.LoanFragment : show
        vm      app.LoanViewModel : loans
        middle  app.LoanRepository : getLoans
        end     app.LoanDao : getAll

        arrows
        app.LoanFragment -> app.LoanViewModel
        app.LoanRepository -> app.LoanDao
        app.LoanViewModel -> app.LoanRepository
    """.trimIndent()

    fun `test edits during the search do not confuse it`() {
        val caret = sample(loans)
        val reads = AtomicInteger()
        val result = map(caret) {
            // Moves everything that the search has a pointer to, several times.
            if (reads.incrementAndGet() in 3..12) runInEdtAndWait {
                val document = FileDocumentManager.getInstance().getDocument(caret.file)!!
                WriteCommandAction.runWriteCommandAction(project) { document.insertString(document.text.indexOf("@Dao"), "// moved\n") }
            }
        }
        assertTrue("only ${reads.get()} reads", reads.get() > 12)
        assertEquals(map, result.trim())
    }

    fun `test a file that is deleted during the search is not on the map`() {
        val caret = sample(loans)
        val reads = AtomicInteger()
        val result = map(caret) {
            if (reads.incrementAndGet() == 3) runInEdtAndWait { runWriteActionAndWait { find("app/LoanFragment.kt").delete(this) } }
        }
        // Nothing leads up to a screen any more.
        assertEquals(
            """
            start: app.LoanRepository.getLoans

            boxes
            middle  app.LoanRepository : getLoans
            end     app.LoanDao : getAll

            arrows
            app.LoanRepository -> app.LoanDao
            """.trimIndent(),
            result.trim(),
        )
    }

    fun `test it stops when it is cancelled`() {
        val caret = sample(loans)
        val reads = AtomicInteger()
        runBlockingMaybeCancellable {
            lateinit var search: Deferred<VerticalMap?>
            search = async(start = CoroutineStart.LAZY) {
                verticalMap(project, caret.file, caret.offset, limit = null) { if (reads.incrementAndGet() == 5) search.cancel() }
            }
            search.join()
            assertTrue(search.isCancelled)
            val before = reads.get()
            delay(200.milliseconds)
            assertEquals(before, reads.get())
            assertTrue("read $before times", before < 15)
        }
    }

    fun `test it waits for indexing`() {
        val caret = sample(loans)
        lateinit var token: com.intellij.openapi.application.AccessToken
        runInEdtAndWait { token = DumbModeTestUtils.startEternalDumbModeTask(project).let { task -> object : com.intellij.openapi.application.AccessToken() {
            override fun finish() = DumbModeTestUtils.endEternalDumbModeTaskAndWaitForSmartMode(project, task)
        } } }
        var isRunning = true
        try {
            runBlockingMaybeCancellable {
                val search = async { verticalMap(project, caret.file, caret.offset, limit = null) }
                delay(300.milliseconds)
                assertFalse(search.isCompleted)
                runInEdtAndWait { token.finish() }
                isRunning = false
                assertEquals(map, withTimeout(60.seconds) { search.await() }?.asText()?.trim())
            }
        } finally {
            if (isRunning) runInEdtAndWait { token.finish() }
            IndexingTestUtil.waitUntilIndexesAreReady(project)
        }
    }

    fun `test a search that runs out of time says so`() = assertEquals(
        """
        start: app.LoanRepository.getLoans

        boxes
        middle  app.LoanRepository : getLoans
        end     app.LoanDao : getAll

        arrows
        app.LoanRepository -> app.LoanDao

        notes
        app.LoanRepository : More uses
        """.trimIndent(),
        map(sample(loans), limit = Duration.ZERO).trim(),
    )
}
