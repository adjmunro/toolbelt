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
        class ExampleFragment(private val books: BookRepository) : Fragment() {
            @Preview @Composable fun Example() { books.getBooks() }
            @PhonePreviews @Composable fun OnPhones() { books.getBooks() }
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

    private fun reported(reporter: String, loan: String = "class LoanRepository(private val api: LoanApi, private val reports: Reports) { suspend fun <caret>renew() { reports.report(\"renew\"); api.renew() } }") = """
        // file: app/Reports.kt
        import io.sentry.Sentry
        import timber.log.Timber

        interface LoanApi { @POST("loans") suspend fun renew() }
        @Dao interface UserDao { @Query("SELECT 1") suspend fun current(): String; @Insert suspend fun insert(user: String) }
        interface Reports { suspend fun report(what: String) }
        $reporter
        $loan
    """

    private val withoutReporter = """
        start: app.LoanRepository.renew

        boxes
        middle  app.LoanRepository : renew
        end     app.LoanApi : renew

        arrows
        app.LoanRepository -> app.LoanApi
    """

    fun `test rule 5 - a crash reporter of the app's own is left out, though it reads preferences`() = check(
        reported(
            """
            class SentryReports(private val preferences: SharedPreferences) : Reports {
                override suspend fun report(what: String) {
                    if (preferences.getBoolean("silent", false)) return
                    val user = preferences.getString("user", null)
                    Sentry.captureMessage("${'$'}what by ${'$'}user")
                }
                fun consent() = preferences.getString("consent", null)
                fun setConsent(given: String) { preferences.edit().putString("consent", given).apply() }
            }
            """,
        ),
        withoutReporter,
    )

    fun `test rule 5 - and a logger that does nothing but log`() = check(
        reported("class LogReports(private val preferences: SharedPreferences) : Reports { override suspend fun report(what: String) { if (preferences.getString(\"log\", null) != null) Timber.d(what) } }"),
        withoutReporter,
    )

    fun `test rule 5 - a crash reporter that also reads a table stays`() = check(
        reported("class SentryReports(private val users: UserDao) : Reports { override suspend fun report(what: String) { Sentry.captureMessage(what + users.current()) } }"),
        """
        start: app.LoanRepository.renew

        boxes
        middle  app.LoanRepository : renew
        middle  app.SentryReports (app.Reports) : report
        end     app.LoanApi : renew
        end     app.UserDao : current

        arrows
        app.LoanRepository -> app.LoanApi
        app.LoanRepository -> app.SentryReports
        app.SentryReports -> app.UserDao
        """,
    )

    fun `test rule 5 - up from what a crash reporter reads, it is left out as well`() = check(
        reported(
            """
            class Consent(private val preferences: SharedPreferences) { fun isGiven() = preferences.getBoolean("consent", false) }
            class SentryReports(private val consent: Consent) : Reports { override suspend fun report(what: String) { if (consent.isGiven()) Sentry.captureMessage(what) } }
            class ConsentFragment(private val consent: Consent) : Fragment() { fun show() { println(consent.isGiven()) } }
            class LoanFragment(private val loans: LoanRepository) : Fragment() { suspend fun show() { loans.renew() } }
            """,
        ).replace("<caret>", "").replace("fun isGiven()", "fun <caret>isGiven()"),
        """
        start: app.Consent.isGiven

        boxes
        ui      app.ConsentFragment : show
        end     app.Consent : isGiven

        arrows
        app.ConsentFragment -> app.Consent
        """,
    )

    fun `test rule 5 - from the crash reporter itself, there is still what it reads`() = check(
        reported(
            """
            class SentryReports(private val users: UserDao) : Reports { override suspend fun <caret>report(what: String) { Sentry.captureMessage(what + users.current()) } }
            class LoanFragment(private val loans: LoanRepository) : Fragment() { suspend fun show() { loans.renew() } }
            """,
        )
            .replace("suspend fun <caret>renew", "suspend fun renew"),
        """
        start: app.SentryReports.report

        boxes
        ui      app.LoanFragment : show
        middle  app.LoanRepository : renew
        middle  app.SentryReports (app.Reports) : report
        end     app.UserDao : current

        arrows
        app.LoanFragment -> app.LoanRepository
        app.LoanRepository -> app.SentryReports
        app.SentryReports -> app.UserDao
        """,
    )

    fun `test rule 5 - a repository that also reports is no crash reporter`() = check(
        reported(
            """
            class UserRepository(private val users: UserDao) : Reports {
                override suspend fun report(what: String) { Sentry.captureMessage(what) }
                suspend fun current() = users.current()
            }
            class SignInUser(private val users: UserDao) { suspend operator fun invoke(user: String) { users.insert(user); Sentry.captureMessage(user) } }
            class LoggedUsers(private val users: UserDao) {
                suspend fun insert(user: String) { try { users.insert(user) } catch (e: Exception) { Sentry.captureException(e) } }
            }
            """,
            "class UserFragment(private val users: UserRepository, private val signIn: SignInUser, private val logged: LoggedUsers) : Fragment() { suspend fun <caret>show() { signIn(users.current()); logged.insert(\"me\") } }",
        ),
        """
        start: app.UserFragment.show

        boxes
        ui      app.UserFragment : show
        middle  app.LoggedUsers : insert
        middle  app.SignInUser : invoke
        middle  app.UserRepository : current
        end     app.UserDao : current, insert

        arrows
        app.LoggedUsers -> app.UserDao
        app.SignInUser -> app.UserDao
        app.UserFragment -> app.LoggedUsers
        app.UserFragment -> app.SignInUser
        app.UserFragment -> app.UserRepository
        app.UserRepository -> app.UserDao
        """,
    )

    private fun bought(shop: String, middle: String, data: String = "app.ShopApi", function: String = "buy") = check(
        """
        // file: app/Shop.kt
        import com.google.firebase.analytics.FirebaseAnalytics
        import timber.log.Timber

        interface ShopApi { @POST("buy") suspend fun buy(item: String): Int }
        @Dao interface OrderDao { @Insert suspend fun insert(order: String): Long }
        $shop
        class ShopFragment(private val shop: Shop) : Fragment() { suspend fun <caret>show() { shop.buy("Emma") } }
        """,
        """
        start: app.ShopFragment.show

        boxes
        ui      app.ShopFragment : show
        middle  app.Shop : $middle
        end     $data : $function

        arrows
        app.Shop -> $data
        app.ShopFragment -> app.Shop
        """,
    )

    fun `test rule 5 - whoever stores something and then logs it stays`() = bought(
        """
        class Shop(private val dao: OrderDao) {
            suspend fun buy(item: String) { val id = dao.insert(item); Timber.d("${'$'}item is ${'$'}id") }
        }
        """,
        "buy", "app.OrderDao", "insert",
    )

    fun `test rule 5 - whoever asks the network and then tells its analytics stays`() = bought(
        """
        class Shop(private val api: ShopApi, private val analytics: FirebaseAnalytics) {
            suspend fun buy(item: String) { val order = api.buy(item); analytics.logEvent("bought", item + order) }
        }
        """,
        "buy",
    )

    fun `test rule 5 - whoever also uses a library without a rule stays`() = check(
        """
        // file: app/Scans.kt
        import com.google.firebase.analytics.FirebaseAnalytics
        import org.barcodes.BarcodeReader

        class ScanRepository(private val reader: BarcodeReader, private val analytics: FirebaseAnalytics) {
            fun scan(): String = reader.read()
            fun rate(stars: Int) { analytics.logEvent("rated", stars) }
        }
        class ScanFragment(private val scans: ScanRepository) : Fragment() { fun <caret>show() { println(scans.scan()) } }
        """,
        """
        start: app.ScanFragment.show

        boxes
        ui      app.ScanFragment : show
        middle  app.ScanRepository : scan

        arrows
        app.ScanFragment -> app.ScanRepository
        """,
    )

    private fun tracked(tracker: String) = check(
        """
        // file: app/Books.kt
        import com.google.firebase.analytics.FirebaseAnalytics
        import com.example.stats.GoogleAnalytics

        @Dao interface BookDao { @Query("SELECT 1") fun getAll(): Int }
        $tracker
        class ScreenReports(private val tracker: Tracker) { fun shown() { tracker.track("books") } }
        class BookRepository(private val dao: BookDao, private val reports: ScreenReports) { fun <caret>getAll(): Int { reports.shown(); return dao.getAll() } }
        """,
        """
        start: app.BookRepository.getAll

        boxes
        middle  app.BookRepository : getAll
        end     app.BookDao : getAll

        arrows
        app.BookRepository -> app.BookDao
        """,
    )

    fun `test rule 5 - a tracker that keeps its analytics in a property is left out, and what only leads to it`() = tracked(
        """
        class Tracker(private val preferences: SharedPreferences, private val analytics: FirebaseAnalytics) {
            fun track(name: String) { if (isOn()) send(name) }
            private fun isOn() = preferences.getString("on", null) == "yes"
            private fun send(name: String) { analytics.logEvent(name, 1) }
        }
        """,
    )

    fun `test rule 5 - a tracker with a library whose name says what it is for is left out`() = tracked(
        """
        class Tracker(private val preferences: SharedPreferences) {
            fun track(name: String) { if (preferences.getString("on", null) == "yes") GoogleAnalytics.screen(name) }
        }
        """,
    )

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
