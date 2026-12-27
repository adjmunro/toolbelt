package nz.adjmunro.toolbelt.verticalmap

import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.progress.runBlockingMaybeCancellable
import com.intellij.testFramework.DumbModeTestUtils
import com.intellij.testFramework.runInEdtAndGet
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
        val indexing = runInEdtAndGet { DumbModeTestUtils.startEternalDumbModeTask(project) }
        var isIndexing = true
        fun finish() {
            if (isIndexing) runInEdtAndWait { DumbModeTestUtils.endEternalDumbModeTaskAndWaitForSmartMode(project, indexing) }
            isIndexing = false
        }
        try {
            runBlockingMaybeCancellable {
                val search = async { verticalMap(project, caret.file, caret.offset, limit = null) }
                delay(300.milliseconds)
                assertFalse(search.isCompleted)
                finish()
                assertEquals(map, withTimeout(60.seconds) { search.await() }?.asText()?.trim())
            }
        } finally {
            finish()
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

    fun `test a screen with a dozen states of three kinds each takes no longer than others`() {
        val states = (1..12).map { "State$it" }
        val caret = sample(
            """
            // file: app/Loans.kt
            ${states.joinToString("\n") { "sealed interface $it { data object Loading : $it; data object Failed : $it; data class Shown(val count: Int) : $it }" }}
            @Dao interface LoanDao { @Query("SELECT 1") fun getAll(): Flow<Int> }
            class LoanViewModel(private val dao: LoanDao) : ViewModel() { ${states.joinToString("\n") { "val in$it: StateFlow<$it> = dao.getAll().map { count -> $it.Shown(count) }.stateIn(viewModelScope, SharingStarted.Eagerly, $it.Loading)" }} }
            @Composable fun <caret>LoanRoute(viewModel: LoanViewModel) {
                ${states.joinToString("\n") { "val of$it by viewModel.in$it.collectAsStateWithLifecycle()" }}
                LoanScreen(${states.joinToString { "of$it" }})
            }
            @Composable fun LoanScreen(${states.joinToString { "of$it: $it" }}) { LoanList(${states.joinToString { "of$it" }}) }
            @Composable fun LoanList(${states.joinToString { "of$it: $it" }}) { Text(ofState1.toString()) }
            """,
        )
        val expected = """
            start: app.LoanRoute

            boxes
            ui      app.LoanRoute
            vm      app.LoanViewModel : ${states.map { "in$it" }.sorted().joinToString()}
            end     app.LoanDao : getAll

            arrows
            app.LoanRoute -> app.LoanViewModel
            app.LoanViewModel -> app.LoanDao
        """.trimIndent()
        assertEquals(expected, runBlockingMaybeCancellable { withTimeout(20.seconds) { verticalMap(project, caret.file, caret.offset, limit = null) } }?.asText()?.trim())
    }

    // One name in ten doesn't resolve in a project that was never built.
    fun `test it goes on around code that does not compile`() {
        val caret = sample(loans)
        myFixture.addFileToProject(
            "app/Broken.kt",
            """
            package app
            class BrokenFragment(private val viewModel: LoanViewModel, private val gone: Gone) : androidx.fragment.app.Fragment() {
                fun show() { gone.start(R.layout.loans) { binding.list.text = "" }; val x: Missing = viewModel.loans; missing(x)
            }
            """.trimIndent(),
        )
        assertEquals(
            map.replace("ui      app.LoanFragment : show", "ui      app.BrokenFragment : show\nui      app.LoanFragment : show")
                .replace("arrows\n", "arrows\napp.BrokenFragment -> app.LoanViewModel\n"),
            map(caret).trim(),
        )
    }
}
