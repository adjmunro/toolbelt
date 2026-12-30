package nz.adjmunro.toolbelt.verticalmap

import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.runBlockingMaybeCancellable
import com.intellij.testFramework.DumbModeTestUtils
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.concurrency.AppExecutorUtil
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import nz.adjmunro.toolbelt.verticalmap.library.LIBRARIES
import nz.adjmunro.toolbelt.verticalmap.library.LibraryRule
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType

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
        val screens = (1..60).joinToString("\n") { "// file: app/Loan$it.kt\nclass Loan$it(private val getLoans: GetLoans) : Fragment() { fun show() { println(getLoans()) } }" }
        val caret = sample("""
            // file: app/Data.kt
            @Dao interface LoanDao { @Query("SELECT 1") fun getAll(): Flow<Int> }
            class GetLoans(private val dao: LoanDao) { operator fun <caret>invoke() = dao.getAll() }
        """.trimIndent() + "\n$screens")
        val reads = AtomicInteger()
        map(caret) { reads.incrementAndGet() }
        val all = reads.getAndSet(0)
        runBlockingMaybeCancellable {
            lateinit var search: Deferred<VerticalMap?>
            search = async(start = CoroutineStart.LAZY) {
                verticalMap(project, caret.file, caret.offset, limit = null) {
                    val number = reads.incrementAndGet()
                    // In the middle of the files that name the class, which is one long question.
                    if (number == 30) search.cancel() else if (number > 30) Thread.sleep(10)
                }
            }
            search.join()
            assertTrue(search.isCancelled)
            val before = reads.get()
            delay(200.milliseconds)
            assertEquals(before, reads.get())
            // Every thread can be in the middle of one.
            assertTrue("read $before times of $all", before < all / 2)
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

        notes
        app.LoanRepository : More uses
        """.trimIndent(),
        map(sample(loans), limit = Duration.ZERO).trim(),
    )

    fun `test a time limit that does not run out changes nothing`() = assertEquals(map, map(sample(loans), limit = 60.seconds).trim())

    /** Takes [time] for whatever is in the block of a `run { }`, and for whatever `@Provides`. */
    private class Slow(private val time: Duration) : LibraryRule {
        override fun opening(call: LibraryCall): Opening? = null.also { if (call.name == "kotlin.run") takeTime() }
        override fun definitionsIn(file: KtFile) = file.collectDescendantsOfType<KtNamedFunction> { it.hasAnnotation("Provides") }

        context(_: KaSession)
        override fun definition(element: KtElement): Definition? = null.also { takeTime() }

        private fun takeTime() = synchronized(this) {
            val start = TimeSource.Monotonic.markNow()
            while (start.elapsedNow() < time) {
                ProgressManager.checkCanceled()
                Thread.sleep(5)
            }
        }
    }

    fun `test what it finds before the time runs out stays, on the way up`() {
        val caret = sample("$loans\nclass SlowFragment(private val repository: LoanRepository) : Fragment() { fun show() { run { println(repository.getLoans()) } } }")
        assertEquals(
            "$map\n\nnotes\napp.LoanRepository : More uses",
            map(caret, limit = 4.seconds, libraries = LIBRARIES + Slow(60.seconds)).trim(),
        )
    }

    fun `test what it finds before the time runs out stays, on the way down`() {
        val caret = sample(
            """
            // file: app/Data.kt
            @Dao interface LoanDao { @Query("SELECT 1") fun getAll(): Flow<Int> }
            interface FineApi { @GET("fines") fun getAll(): Flow<Int> }
            interface Fines { fun getFines(): Flow<Int> }
            class RemoteFines(private val api: FineApi) : Fines { override fun getFines() = api.getAll() }
            @dagger.Module object FineModule { @dagger.Provides fun fines(api: FineApi): Fines = RemoteFines(api) }
            class LoanFragment(private val loans: LoanDao, private val fines: Fines) : Fragment() { fun <caret>show() { println(loans.getAll()); println(fines.getFines()) } }
            """,
        )
        assertEquals(
            """
            start: app.LoanFragment.show

            boxes
            ui      app.LoanFragment : show
            end     app.LoanDao : getAll

            arrows
            app.LoanFragment -> app.LoanDao

            notes
            app.LoanFragment : More uses
            """.trimIndent(),
            map(caret, limit = 4.seconds, libraries = LIBRARIES + Slow(60.seconds)).trim(),
        )
    }

    fun `test files that name the class come first, in case time runs out`() {
        // Each calls a function of the same name, and comes before the only one that matters.
        val others = (100..199).joinToString("\n") { "// file: app/Another$it.kt\nclass Another$it : Fragment() { fun show() { run { println(other().getLoans()) } } }" }
        val caret = sample("$loans\n// file: app/Others.kt\nclass Others { fun getLoans() = 1 }\nfun other() = Others()\n${others}")
        assertEquals(
            "$map\n\nnotes\napp.LoanRepository : More uses",
            map(caret, limit = 2.seconds, libraries = LIBRARIES + Slow(30.milliseconds)).trim(),
        )
    }

    fun `test the time limit does not count indexing`() {
        val caret = sample(loans)
        val reads = AtomicInteger()
        val result = map(caret, limit = 3.seconds) {
            if (reads.incrementAndGet() != 5) return@map
            val indexing = runInEdtAndGet { DumbModeTestUtils.startEternalDumbModeTask(project) }
            AppExecutorUtil.getAppScheduledExecutorService().schedule({
                runInEdtAndWait { DumbModeTestUtils.endEternalDumbModeTaskAndWaitForSmartMode(project, indexing) }
            }, 4, TimeUnit.SECONDS)
        }
        assertEquals(map, result.trim())
    }

    /** Fails on some code, as the Kotlin plugin does. */
    private object Failing : LibraryRule {
        override fun opening(call: LibraryCall): Opening? = if (call.name == "kotlin.run") error("can't read this") else null
        override fun definitionsIn(file: KtFile) = file.collectDescendantsOfType<KtNamedFunction> { it.name == "broken" }

        context(_: KaSession)
        override fun definition(element: KtElement): Definition? = error("can't read this either")
    }

    fun `test a function that nobody can read only costs itself`() {
        val caret = sample("$loans\nclass BrokenFragment(private val loans: LoanRepository) : Fragment() { fun show() { run { println(loans.getLoans()) } } }")
        assertEquals(map, map(caret, libraries = LIBRARIES + Failing).trim())
    }

    private val injected = """
        // file: app/Data.kt
        @Dao interface LoanDao { @Query("SELECT 1") fun getAll(): Flow<Int> }
        interface Loans { fun getLoans(): Flow<Int> }
        class RoomLoans(private val dao: LoanDao) : Loans { override fun getLoans() = dao.getAll() }
        class DemoLoans : Loans { override fun getLoans() = flowOf(1) }
        class LoanFragment(private val loans: Loans) : Fragment() { fun <caret>show() { println(loans.getLoans()) } }
    """

    private val injectedMap = """
        start: app.LoanFragment.show

        boxes
        ui      app.LoanFragment : show
        middle  app.RoomLoans (app.Loans) : getLoans
        end     app.LoanDao : getAll

        arrows
        app.LoanFragment -> app.RoomLoans
        app.RoomLoans -> app.LoanDao

        labels
        app.RoomLoans : app.%s
    """.trimIndent()

    fun `test a definition that nobody can read only costs itself`() {
        val caret = sample("$injected\n@dagger.Module object LoanModule { @dagger.Provides fun broken(loans: Loans): String = \"\"; @dagger.Provides fun loans(dao: LoanDao): Loans = RoomLoans(dao) }")
        assertEquals(injectedMap.format("LoanModule.loans"), map(caret, libraries = LIBRARIES + Failing).trim())
    }

    fun `test each definition of a long module has a read of its own`() {
        val definitions = (1..100).joinToString("\n") { "factory { LoanCounter$it(get<Loans>()) }" }
        val caret = sample(
            """
            $injected
            ${(1..100).joinToString("\n") { "class LoanCounter$it(private val loans: Loans)" }}
            // file: app/Module.kt
            import org.koin.dsl.*
            val loanModule = module {
                single<Loans> { RoomLoans(get()) }
                $definitions
            }
            """,
        )
        val reads = AtomicInteger()
        assertEquals(injectedMap.format("loanModule"), map(caret) { reads.incrementAndGet() }.trim())
        assertTrue("only ${reads.get()} reads", reads.get() > 100)
    }

    fun `test a function of 5000 lines does not keep it from finishing while someone types`() {
        val lines = (1..2500).joinToString("\n") { "val a$it = getLoans\nprintln(getLoans + a$it)" }
        val caret = sample(
            """
            // file: app/Data.kt
            interface LoanApi { @GET("loans") fun getAll(): Int }
            class LoanRepository(private val api: LoanApi) {
                val <caret>getLoans get() = api.getAll()
                fun all() { $lines }
            }
            class LoanFragment(private val loans: LoanRepository) : Fragment() { fun show() { loans.all() } }
            // file: app/Typing.kt
            fun typing() {
            }
            """,
        )
        val document = runInEdtAndGet { FileDocumentManager.getInstance().getDocument(find("app/Typing.kt"))!! }
        val result = runBlockingMaybeCancellable {
            val typing = launch(Dispatchers.Default) {
                while (true) {
                    delay(1.seconds)
                    runInEdtAndWait { WriteCommandAction.runWriteCommandAction(project) { document.insertString(document.text.indexOf("{\n") + 2, "println()\n") } }
                }
            }
            withTimeoutOrNull(60.seconds) { verticalMap(project, caret.file, caret.offset, limit = null) }.also { typing.cancel() }
        }
        assertEquals(
            """
            start: app.LoanRepository.getLoans

            boxes
            ui      app.LoanFragment : show
            middle  app.LoanRepository : all, getLoans
            end     app.LoanApi : getAll

            arrows
            app.LoanFragment -> app.LoanRepository
            app.LoanRepository -> app.LoanApi
            """.trimIndent(),
            result?.asText()?.trim(),
        )
    }

    fun `test a screen with fifteen states of three kinds each takes no longer than others`() {
        val states = (1..15).map { "State$it" }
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
        // Following every combination takes minutes on any machine, or all of its memory. This takes a second.
        assertEquals(expected, runBlockingMaybeCancellable { withTimeout(60.seconds) { verticalMap(project, caret.file, caret.offset, limit = null) } }?.asText()?.trim())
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
