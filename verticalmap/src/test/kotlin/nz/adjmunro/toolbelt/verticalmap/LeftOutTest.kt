package nz.adjmunro.toolbelt.verticalmap

import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.GeneratedSourcesFilter
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.runInEdtAndWait

/** Rule 11: what is no part of the app, and functions that only run a block. */
class LeftOutTest : VerticalMapTestCase() {
    private val books = """
        // file: app/Books.kt
        @Dao interface BookDao { @Query("SELECT 1") fun getAll(): Flow<Int> }
        class BookRepository(private val dao: BookDao) { fun <caret>getBooks() = dao.getAll() }
        class BookFragment(private val books: BookRepository) : Fragment() { fun show() { books.getBooks() } }
    """.trimIndent()

    private val map = """
        start: app.BookRepository.getBooks

        boxes
        ui      app.BookFragment : show
        middle  app.BookRepository : getBooks
        end     app.BookDao : getAll

        arrows
        app.BookFragment -> app.BookRepository
        app.BookRepository -> app.BookDao
    """

    fun `test rule 11 - previews`() = check(
        """
        $books
        annotation class PhonePreviews
        @PhonePreviews @Composable fun BookScreenPreview() { ExampleFragment(TODO()).show() }
        class ExampleFragment(private val books: BookRepository) : Fragment() {
            @Preview @Composable fun Example() { books.getBooks() }
            fun show() { }
        }
        """,
        map,
    )

    fun `test rule 11 - tests`() {
        val caret = sample(books)
        val folder = myFixture.tempDirFixture.findOrCreateDir("tests")
        runInEdtAndWait { runWriteActionAndWait { PsiTestUtil.addSourceRoot(module, folder, true) } }
        try {
            myFixture.addFileToProject("tests/BooksTest.kt", "package app\nclass FakeActivity(val books: BookRepository) : android.app.Activity() { fun show() { books.getBooks() } }")
            assertEquals(map.trimIndent().trim(), map(caret).trim())
        } finally {
            runInEdtAndWait { runWriteActionAndWait { PsiTestUtil.removeSourceRoot(module, folder) } }
        }
    }

    fun `test rule 11 - generated code`() {
        GeneratedSourcesFilter.EP_NAME.point.registerExtension(object : GeneratedSourcesFilter() {
            override fun isGeneratedSource(file: VirtualFile, project: Project) = "generated" in file.path
        }, testRootDisposable)
        val caret = sample(books)
        myFixture.addFileToProject("generated/Books.kt", "package app\nclass GeneratedActivity(val books: BookRepository) : android.app.Activity() { fun show() { books.getBooks() } }")
        assertEquals(map.trimIndent().trim(), map(caret).trim())
    }

    fun `test rule 11 - a function that only runs a block, but what is in the block counts`() = check(
        """
        // file: app/Loans.kt
        @Dao interface LoanDao { @Insert fun insert(loan: Int) }
        @Dao interface ErrorDao { @Insert fun insert(error: String) }
        class ErrorLog(private val dao: ErrorDao) { fun catching(block: () -> Unit) { try { block() } catch (e: Exception) { dao.insert("") } } }
        class LoanViewModel(private val dao: LoanDao, private val errors: ErrorLog) : ViewModel() {
            fun lend() = errors.catching { dao.insert(1) }
        }
        @Composable fun Frame(content: @Composable () -> Unit) { Column(content) }
        @Composable fun LoanPanel(viewModel: LoanViewModel, content: @Composable () -> Unit) { viewModel.lend(); Column(content) }
        @Composable fun <caret>LoanScreen(viewModel: LoanViewModel) { Frame { LoanPanel(viewModel) { Text("") } } }
        """,
        """
        start: app.LoanScreen

        boxes
        ui      app.LoanPanel
        ui      app.LoanScreen
        vm      app.LoanViewModel : lend
        end     app.LoanDao : insert

        arrows
        app.LoanPanel -> app.LoanViewModel
        app.LoanScreen -> app.LoanPanel
        app.LoanViewModel -> app.LoanDao
        """,
    )

    fun `test rule 11 - a function that takes a block and writes the state is followed`() = check(
        """
        // file: app/Loans.kt
        @Dao interface LoanDao { @Insert fun insert(loan: Int) }
        @Dao interface VisitDao { @Insert fun insert(visit: Int) }
        class LoanViewModel(private val loans: LoanDao, private val visits: VisitDao) : ViewModel() {
            private val isBusy = MutableStateFlow(false)
            fun lend() = busy { loans.insert(1) }
            private fun busy(block: () -> Unit) { isBusy.value = true; visits.insert(1); block() }
        }
        class LoanFragment(private val viewModel: LoanViewModel) : Fragment() { fun <caret>show() { viewModel.lend() } }
        """,
        """
        start: app.LoanFragment.show

        boxes
        ui      app.LoanFragment : show
        vm      app.LoanViewModel : busy, lend
        end     app.LoanDao : insert
        end     app.VisitDao : insert

        arrows
        app.LoanFragment -> app.LoanViewModel
        app.LoanViewModel -> app.LoanDao
        app.LoanViewModel -> app.VisitDao
        """,
    )
}
