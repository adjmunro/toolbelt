package nz.adjmunro.toolbelt.verticalmap

/** Rules 1 to 6: where a path goes, where it ends, and what stays. */
class PathTest : VerticalMapTestCase() {
    fun `test a function leads up to the screen and down to the table`() = check(
        """
        // file: app/data/Books.kt
        data class Book(val title: String)
        @Entity data class BookEntity(val title: String)
        fun BookEntity.toBook() = Book(title)

        @Dao interface BookDao {
            @Query("SELECT * FROM BookEntity") fun getAll(): Flow<List<BookEntity>>
        }
        interface BookRepository {
            fun <caret>getBooks(): Flow<List<Book>>
        }
        class OfflineBookRepository @Inject constructor(private val dao: BookDao) : BookRepository {
            override fun getBooks(): Flow<List<Book>> = dao.getAll().map { rows -> rows.map(BookEntity::toBook) }
        }
        @dagger.Module interface DataModule {
            @dagger.Binds fun bindsBooks(books: OfflineBookRepository): BookRepository
        }
        // file: app/ui/BooksScreen.kt
        class BooksViewModel(repository: app.data.BookRepository) : ViewModel() {
            val uiState: StateFlow<List<app.data.Book>> = repository.getBooks().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
        }
        @Composable fun BooksScreen(viewModel: BooksViewModel = hiltViewModel()) {
            val state by viewModel.uiState.collectAsStateWithLifecycle()
            Text(state.size.toString())
        }
        // file: app/Navigation.kt
        @Composable fun AppNavigation(controller: NavController) {
            NavHost(controller, "books") { composable("books") { app.ui.BooksScreen() } }
        }
        """,
        """
        start: app.data.BookRepository.getBooks

        boxes
        ui      app.ui.BooksScreen
        vm      app.ui.BooksViewModel : uiState
        middle  app.data.OfflineBookRepository (app.data.BookRepository) : getBooks
        end     app.data.BookDao : getAll

        arrows
        app.data.OfflineBookRepository -> app.data.BookDao
        app.ui.BooksScreen -> app.ui.BooksViewModel
        app.ui.BooksViewModel -> app.data.OfflineBookRepository

        labels
        app.data.OfflineBookRepository : app.data.DataModule.bindsBooks

        opened by
        app.ui.BooksScreen : app.AppNavigation

        data
        app.data.Book
        app.data.BookEntity
        """,
    )

    fun `test rule 1 - a path never turns round`() = check(
        """
        // file: app/Loans.kt
        @Dao interface BookDao { @Query("SELECT 1") fun getAll(): Flow<Int> }
        @Dao interface MemberDao { @Query("SELECT 1") fun getMember(): Flow<Int> }
        class BookRepository(private val dao: BookDao) { fun <caret>getBooks() = dao.getAll() }
        class MemberRepository(private val dao: MemberDao) { fun getMember() = dao.getMember() }
        class LoanViewModel(books: BookRepository, members: MemberRepository) : ViewModel() {
            val books = books.getBooks()
            val member = members.getMember()
        }
        class LoanFragment(private val viewModel: LoanViewModel) : Fragment() {
            fun show() { println(viewModel.books); println(viewModel.member) }
        }
        class BackupService(private val dao: BookDao) : Service() { fun backUp() { dao.getAll() } }
        """,
        """
        start: app.BookRepository.getBooks

        boxes
        ui      app.LoanFragment : show
        vm      app.LoanViewModel : books
        middle  app.BookRepository : getBooks
        end     app.BookDao : getAll

        arrows
        app.BookRepository -> app.BookDao
        app.LoanFragment -> app.LoanViewModel
        app.LoanViewModel -> app.BookRepository
        """,
    )

    fun `test rule 2 - calls, properties and references count, and being mentioned does not`() = check(
        """
        // file: app/Shelves.kt
        @Dao interface ShelfDao { @Query("SELECT 1") fun getAll(): Flow<Int> }
        class ShelfRepository(private val dao: ShelfDao) {
            fun <caret>getShelves() = dao.getAll()
            val count get() = getShelves()
        }
        class ByReference(private val shelves: ShelfRepository) : Service() { fun start() { listOf(1).map { shelves::getShelves } } }
        class ByProperty(private val shelves: ShelfRepository) : Service() { fun start() { println(shelves.count) } }
        class OnlyMentions(private val shelves: ShelfRepository) : Service() { fun start(other: ShelfRepository?) { println("getShelves") } }
        """,
        """
        start: app.ShelfRepository.getShelves

        boxes
        ui      app.ByProperty : start
        ui      app.ByReference : start
        middle  app.ShelfRepository : count, getShelves
        end     app.ShelfDao : getAll

        arrows
        app.ByProperty -> app.ShelfRepository
        app.ByReference -> app.ShelfRepository
        app.ShelfRepository -> app.ShelfDao
        """,
    )

    fun `test rule 3 - down only moves towards the data`() = check(
        """
        // file: app/Returns.kt
        @Dao interface LoanDao { @Insert fun insert(loan: Int) }
        @Dao interface ReminderDao { @Insert fun insert(reminder: Int) }
        class ReminderView(private val dao: ReminderDao) : android.view.View() { fun show() = dao.insert(1) }
        class LoanRepository(private val dao: LoanDao, private val reminder: ReminderView) {
            fun <caret>returnBook() { dao.insert(1); reminder.show() }
        }
        """,
        """
        start: app.LoanRepository.returnBook

        boxes
        middle  app.LoanRepository : returnBook
        end     app.LoanDao : insert

        arrows
        app.LoanRepository -> app.LoanDao
        """,
    )

    fun `test rule 3 - up only moves towards the UI`() = check(
        """
        // file: app/Returns.kt
        @Dao interface LoanDao { @Insert fun insert(loan: Int) }
        class ReturnViewModel(private val dao: LoanDao) : ViewModel() { fun <caret>reload() = dao.insert(1) }
        class ReturnFragment(private val viewModel: ReturnViewModel) : Fragment() { fun show() = viewModel.reload() }
        class SyncRepository(private val viewModel: ReturnViewModel) { fun sync() = viewModel.reload() }
        class SyncService(private val repository: SyncRepository) : Service() { fun start() = repository.sync() }
        """,
        """
        start: app.ReturnViewModel.reload

        boxes
        ui      app.ReturnFragment : show
        vm      app.ReturnViewModel : reload
        end     app.LoanDao : insert

        arrows
        app.ReturnFragment -> app.ReturnViewModel
        app.ReturnViewModel -> app.LoanDao
        """,
    )

    fun `test rule 4 - ends at whatever Android starts, and says what opens a screen`() = check(
        """
        // file: app/Fines.kt
        @Dao interface FineDao { @Query("SELECT 1") fun getAll(): Flow<Int> }
        class FineRepository(private val dao: FineDao) { fun <caret>getFines() = dao.getAll() }

        class FineFragment(private val fines: FineRepository) : Fragment() { fun show() = fines.getFines() }
        class FineActivity(private val fines: FineRepository) : Activity() { fun show() = fines.getFines() }
        class HomeActivity : Activity() {
            fun openFragment(fragment: FineFragment) { fragment.show() }
            fun openActivity(activity: FineActivity) { startActivity(Intent(this, FineActivity::class.java)); activity.show() }
        }
        class FineService(private val fines: FineRepository) : Service() { fun start() = fines.getFines() }
        class FineReceiver(private val fines: FineRepository) : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) { fines.getFines() }
        }
        class FineProvider(private val fines: FineRepository) : ContentProvider() {
            override fun query(): String = fines.getFines().toString()
        }
        class FineWorker(private val fines: FineRepository) : CoroutineWorker() {
            override suspend fun doWork(): Result { fines.getFines(); return Result() }
        }
        """,
        """
        start: app.FineRepository.getFines

        boxes
        ui      app.FineActivity : show
        ui      app.FineFragment : show
        ui      app.FineProvider : query
        ui      app.FineReceiver : onReceive
        ui      app.FineService : start
        ui      app.FineWorker : doWork
        middle  app.FineRepository : getFines
        end     app.FineDao : getAll

        arrows
        app.FineActivity -> app.FineRepository
        app.FineFragment -> app.FineRepository
        app.FineProvider -> app.FineRepository
        app.FineReceiver -> app.FineRepository
        app.FineRepository -> app.FineDao
        app.FineService -> app.FineRepository
        app.FineWorker -> app.FineRepository

        opened by
        app.FineActivity : app.HomeActivity.openActivity
        """,
    )

    fun `test rule 4 - a composable is a screen if navigation or an Activity opens it`() = check(
        """
        // file: app/Fines.kt
        @Dao interface FineDao { @Query("SELECT 1") fun getAll(): Flow<Int> }
        class FineRepository(private val dao: FineDao) { fun <caret>getFines() = dao.getAll() }
        class FineViewModel(fines: FineRepository) : ViewModel() { val fines = fines.getFines() }

        @Composable fun FineList(viewModel: FineViewModel) { Text(viewModel.fines.toString()) }
        @Composable fun FineScreen(viewModel: FineViewModel) { FineList(viewModel) }
        @Composable fun FineApp(viewModel: FineViewModel) { FineList(viewModel) }
        @Composable fun Showcase(viewModel: FineViewModel) { FineScreen(viewModel); FineApp(viewModel) }
        fun NavGraphBuilder.fineScreen(viewModel: FineViewModel) { composable("fines") { Column { FineScreen(viewModel) } } }
        class MainActivity(private val viewModel: FineViewModel) : ComponentActivity() {
            override fun onCreate(state: android.os.Bundle?) { setContent { FineApp(viewModel) } }
        }
        class ShowcaseActivity(private val viewModel: FineViewModel) : ComponentActivity() {
            override fun onCreate(state: android.os.Bundle?) { setContent { Showcase(viewModel) } }
        }
        """,
        """
        start: app.FineRepository.getFines

        boxes
        ui      app.FineApp
        ui      app.FineList
        ui      app.FineScreen
        vm      app.FineViewModel : fines
        middle  app.FineRepository : getFines
        end     app.FineDao : getAll

        arrows
        app.FineApp -> app.FineList
        app.FineList -> app.FineViewModel
        app.FineRepository -> app.FineDao
        app.FineScreen -> app.FineList
        app.FineViewModel -> app.FineRepository

        opened by
        app.FineApp : app.MainActivity.onCreate
        app.FineScreen : app.fineScreen
        """,
    )

    fun `test rule 4 - ends at the first network or storage class`() = check(
        """
        // file: app/Search.kt
        import androidx.datastore.core.DataStore
        import io.ktor.client.HttpClient
        import io.ktor.client.request.get

        class TokenStore(private val store: DataStore<String>) { fun token() = store.data }
        class CatalogueClient(private val client: HttpClient, private val tokens: TokenStore) {
            suspend fun search(text: String) { client.get(text + tokens.token() + page()) }
            private fun page() = 1
        }
        class Catalogue(private val client: CatalogueClient) { suspend fun <caret>find(text: String) = client.search(text) }
        """,
        """
        start: app.Catalogue.find

        boxes
        middle  app.Catalogue : find
        end     app.CatalogueClient : search

        arrows
        app.Catalogue -> app.CatalogueClient
        """,
    )

    fun `test rule 5 - only what leads to an end stays`() = check(
        """
        // file: app/Loans.kt
        import com.google.gson.Gson
        import timber.log.Timber

        @Dao interface LoanDao { @Query("SELECT 1") fun getAll(): Flow<Int> }
        object LoanLog { fun loaded() { Timber.d("loaded") } }
        object LoanJson { fun write(): String = Gson().toJson(1) }
        object DueDates { fun next() = java.time.LocalDate.now().plusDays(21) }
        class LoanRepository(private val dao: LoanDao) {
            fun getLoans(): Flow<Int> { LoanLog.loaded(); LoanJson.write(); DueDates.next(); return dao.getAll() }
        }
        class LoanViewModel(loans: LoanRepository) : ViewModel() { val loans = loans.getLoans() }
        @Composable fun LibraryTheme(content: @Composable () -> Unit) { Column(content) }
        @Composable fun TitleBar() { Text("Loans") }
        @Composable fun <caret>LoanScreen(viewModel: LoanViewModel) { LibraryTheme { TitleBar(); Text(viewModel.loans.toString()) } }
        @Composable fun Unused(viewModel: LoanViewModel) { LoanScreen(viewModel) }
        """,
        """
        start: app.LoanScreen

        boxes
        ui      app.LoanScreen
        vm      app.LoanViewModel : loans
        middle  app.LoanRepository : getLoans
        end     app.LoanDao : getAll

        arrows
        app.LoanRepository -> app.LoanDao
        app.LoanScreen -> app.LoanViewModel
        app.LoanViewModel -> app.LoanRepository
        """,
    )

    fun `test rule 5 - whoever calls a library without a rule stays, and the path goes on`() = check(
        """
        // file: app/Checkout.kt
        import org.barcodes.BarcodeReader

        @Dao interface BookDao { @Query("SELECT 1") fun find(code: String): Int }
        class BookFinder(private val dao: BookDao) { fun find(code: String) = dao.find(code) }
        class Scanner(private val finder: BookFinder) { fun scan() = finder.find(BarcodeReader().read()) }
        class Stamp { fun print() = BarcodeReader().read() }
        class Desk(private val scanner: Scanner, private val stamp: Stamp) { fun <caret>checkOut() { scanner.scan(); stamp.print() } }
        """,
        """
        start: app.Desk.checkOut

        boxes
        middle  app.BookFinder : find
        middle  app.Desk : checkOut
        middle  app.Scanner : scan
        middle  app.Stamp : print
        end     app.BookDao : find

        arrows
        app.BookFinder -> app.BookDao
        app.Desk -> app.Scanner
        app.Desk -> app.Stamp
        app.Scanner -> app.BookFinder
        """,
    )

    fun `test rule 5 - if only the start is left, it shows one step each way`() = check(
        """
        // file: app/Labels.kt
        fun shorten(title: String) = trimmed(title)
        fun trimmed(title: String) = title.trim()
        class LabelMaker { fun <caret>label(title: String) = shorten(title) }
        class LabelPrinter(private val maker: LabelMaker) { fun print() = maker.label("Emma") }
        class LabelReport(private val printer: LabelPrinter) { fun write() = printer.print() }
        """,
        """
        start: app.LabelMaker.label

        boxes
        middle  app.LabelMaker : label
        middle  app.LabelPrinter : print
        middle  app.shorten

        arrows
        app.LabelMaker -> app.shorten
        app.LabelPrinter -> app.LabelMaker
        """,
    )

    fun `test rule 6 - whatever fills the table from the network joins the map`() = check(
        """
        // file: app/Books.kt
        @Entity(tableName = "books") data class BookEntity(val title: String)
        data class BookWithLoans(@Embedded val book: BookEntity, val loans: Int)
        @Dao interface BookDao {
            @Query("SELECT * FROM books") fun getAll(): Flow<List<BookWithLoans>>
            @Insert suspend fun insertAll(books: List<BookEntity>)
            @Delete suspend fun delete(book: BookEntity)
            @Insert suspend fun insertMember(name: String)
        }
        interface BookApi { @GET("books") suspend fun getBooks(): List<String> }
        class BookRepository(private val dao: BookDao, private val api: BookApi) {
            fun <caret>getBooks() = dao.getAll()
            suspend fun sync() { store(api.getBooks()) }
            private suspend fun store(titles: List<String>) { dao.insertAll(titles.map { BookEntity(it) }) }
            suspend fun remove() { api.getBooks(); dao.delete(BookEntity("")) }
        }
        class ExampleBooks(private val dao: BookDao) { suspend fun add() { dao.insertAll(emptyList()) } }
        class SyncWorker(private val books: BookRepository) : CoroutineWorker() {
            override suspend fun doWork(): Result { books.sync(); return Result() }
        }
        class BookViewModel(private val books: BookRepository) : ViewModel() {
            val all = books.getBooks()
            suspend fun refresh() { books.sync() }
        }
        class BookFragment(private val viewModel: BookViewModel) : Fragment() {
            suspend fun show() { println(viewModel.all); viewModel.refresh() }
        }
        """,
        """
        start: app.BookRepository.getBooks

        boxes
        ui      app.BookFragment : show
        ui      app.SyncWorker : doWork
        vm      app.BookViewModel : all
        middle  app.BookRepository : getBooks, store, sync
        end     app.BookApi : getBooks
        end     app.BookDao : getAll, insertAll

        arrows
        app.BookFragment -> app.BookViewModel
        app.BookRepository -> app.BookApi
        app.BookRepository -> app.BookDao
        app.BookViewModel -> app.BookRepository
        app.SyncWorker -> app.BookRepository

        data
        app.BookEntity
        app.BookWithLoans
        """,
    )

    fun `test rule 6 - a worker counts even if it reads a file in place of the network`() = check(
        """
        // file: app/Books.kt
        @Entity data class BookEntity(val title: String)
        interface EntityDao<T> { @Insert suspend fun insertAll(rows: List<T>) }
        @Dao interface BookDao : EntityDao<BookEntity> { @Query("SELECT title FROM BookEntity") fun getTitles(): Flow<List<String>> }
        class BookImporter(private val dao: BookDao) { suspend fun import() { dao.insertAll(emptyList()) } }
        class ImportWorker(private val importer: BookImporter) : CoroutineWorker() {
            override suspend fun doWork(): Result { importer.import(); return Result() }
        }
        class Titles(private val dao: BookDao) { fun <caret>getTitles() = dao.getTitles() }
        """,
        """
        start: app.Titles.getTitles

        boxes
        ui      app.ImportWorker : doWork
        middle  app.BookImporter : import
        middle  app.Titles : getTitles
        end     app.BookDao : getTitles, insertAll

        arrows
        app.BookImporter -> app.BookDao
        app.ImportWorker -> app.BookImporter
        app.Titles -> app.BookDao
        """,
    )
}
