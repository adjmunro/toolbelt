package nz.adjmunro.toolbelt.verticalmap

import com.intellij.openapi.progress.runBlockingMaybeCancellable

/** Which function leads to which, so that the path of a single one can stand out. */
class CallsTest : VerticalMapTestCase() {
    private fun draw(code: String): VerticalMap {
        val caret = sample(code)
        return runBlockingMaybeCancellable { verticalMap(project, caret.file, caret.offset, limit = null) }!!
    }

    private fun MapSpot.short() = listOfNotNull(box.substringAfterLast('.'), function).joinToString(".")

    private fun VerticalMap.lines() = calls.map { "${it.from.short()} > ${it.to.short()}" }

    private fun checkCalls(code: String, expected: String) {
        val map = draw(code)
        assertEquals(expected.trimIndent().trim().lines().sorted(), map.lines().sorted())
        // An arrow without a call could never light up, and a call without an arrow would light up out of nowhere.
        assertEquals(map.arrows.map { it.from to it.to }.toSet(), map.calls.map { it.from.box to it.to.box }.filter { it.first != it.second }.toSet())
        for (spot in map.calls.flatMap { listOf(it.from, it.to) } + map.startsAt) {
            val box = map.boxes.first { it.name == spot.box }
            assertTrue("$spot has a row", spot.function == null || box.functions.any { it.name == spot.function })
        }
    }

    fun `test each function of a class has its own way down`() = checkCalls(
        """
        // file: app/Loans.kt
        @Dao interface LoanDao { @Query("SELECT 1") fun getAll(): Flow<Int>; @Insert fun insert(loan: Int) }
        class LoanRepository(private val dao: LoanDao) {
            val loans = dao.getAll()
            fun lend() { dao.insert(1) }
        }
        class LoanViewModel(private val repository: LoanRepository) : ViewModel() {
            val loans = repository.loans
            fun lend() { repository.lend() }
        }
        class <caret>LoanFragment(private val viewModel: LoanViewModel) : Fragment() {
            fun show() { println(viewModel.loans) }
            fun press() { viewModel.lend() }
        }
        """,
        """
        LoanFragment.press > LoanViewModel.lend
        LoanFragment.show > LoanViewModel.loans
        LoanRepository.lend > LoanDao.insert
        LoanRepository.loans > LoanDao.getAll
        LoanViewModel.lend > LoanRepository.lend
        LoanViewModel.loans > LoanRepository.loans
        """,
    )

    fun `test state leads to what writes it, through the helper in between`() = checkCalls(
        """
        // file: app/Search.kt
        @Dao interface BookDao { @Query("SELECT 1") suspend fun find(): Int }
        class SearchViewModel(private val dao: BookDao) : ViewModel() {
            private val mutableState = MutableStateFlow(0)
            val state = mutableState.asStateFlow()
            fun <caret>search() { viewModelScope.launch { show(dao.find()) } }
            private fun show(found: Int) { mutableState.value = found }
        }
        @Composable fun SearchScreen(viewModel: SearchViewModel) { val state by viewModel.state.collectAsStateWithLifecycle(); Text(state.toString()) }
        class SearchActivity : ComponentActivity() { fun open(viewModel: SearchViewModel) { setContent { SearchScreen(viewModel) } } }
        """,
        """
        SearchScreen > SearchViewModel.state
        SearchViewModel.mutableState > SearchViewModel.show
        SearchViewModel.search > BookDao.find
        SearchViewModel.show > SearchViewModel.search
        SearchViewModel.state > SearchViewModel.mutableState
        """,
    )

    fun `test a function and a constructor are the box itself`() = checkCalls(
        """
        // file: app/Shelves.kt
        @Dao interface ShelfDao { @Query("SELECT 1") fun getAll(): Flow<Int> }
        fun <caret>countShelves(dao: ShelfDao) = dao.getAll()
        class ShelfFragment(dao: ShelfDao) : Fragment() { init { println(countShelves(dao)) } }
        """,
        """
        ShelfFragment > countShelves
        countShelves > ShelfDao.getAll
        """,
    )

    fun `test it knows where the start is, whatever the box is called`() {
        val code = """
            // file: app/Books.kt
            @Dao interface BookDao { @Query("SELECT 1") fun getAll(): Flow<Int> }
            interface BookRepository { fun getBooks(): Flow<Int> }
            class OfflineBooks(private val dao: BookDao) : BookRepository { override fun getBooks() = dao.getAll() }
            class OtherBooks(private val dao: BookDao) : BookRepository { override fun getBooks() = dao.getAll() }
        """
        val ofFunction = draw(code.replace("fun getBooks(): Flow", "fun <caret>getBooks(): Flow"))
        assertEquals(listOf("OfflineBooks.getBooks", "OtherBooks.getBooks"), ofFunction.startsAt.map { it.short() }.sorted())
        val ofClass = draw(code.replace("app/", "other/").replace("interface BookRepository", "interface <caret>BookRepository"))
        assertEquals(listOf("OfflineBooks", "OtherBooks"), ofClass.startsAt.map { it.short() }.sorted())
        assertFalse(ofClass.leadsNowhere)
    }

    fun `test it says when nothing leads to an end`() {
        assertTrue(draw("// file: app/Desk.kt\nclass Desk { fun open() = greet(); fun <caret>greet() {} }").leadsNowhere)
    }

    fun `test data classes know who uses them, and the network is told from storage`() {
        val map = draw(
            """
            // file: app/Books.kt
            data class BookDto(val title: String)
            @Entity data class BookEntity(val title: String)
            data class Book(val title: String)
            interface BookApi { @GET("books") suspend fun fetch(): List<BookDto> }
            @Dao interface BookDao { @Query("SELECT 1") fun getAll(): Flow<List<BookEntity>> }
            class BookRepository(private val dao: BookDao, private val api: BookApi) {
                fun <caret>getBooks(): Flow<List<Book>> = dao.getAll().map { rows -> api.fetch(); rows.map { Book(it.title) } }
            }
            """,
        )
        assertEquals(
            listOf("app.Book by BookRepository.getBooks", "app.BookDto by BookApi.fetch", "app.BookEntity by BookDao.getAll"),
            map.data.map { data -> "${data.name} by ${data.usedBy.joinToString { it.short() }}" },
        )
        assertEquals(listOf("BookApi"), map.boxes.filter { it.isNetwork }.map { it.name.substringAfterLast('.') })
    }

    /** The path that fills the table stops at the ViewModel, as that is on the map already. Its button is no less on the way. */
    fun `test the screen leads to what it calls on a box that was there already`() = checkCalls(
        """
        // file: app/Books.kt
        interface BookApi { @GET("books") suspend fun fetch(): Int }
        @Entity data class BookEntity(val title: String)
        @Dao interface BookDao {
            @Query("SELECT * FROM BookEntity") fun <caret>getAll(): Flow<List<BookEntity>>
            @Insert suspend fun insert(books: List<BookEntity>)
        }
        class BookSync(private val api: BookApi, private val dao: BookDao) { suspend fun sync() { api.fetch(); dao.insert(emptyList()) } }
        class BookViewModel(dao: BookDao, private val sync: BookSync) : ViewModel() {
            val books = dao.getAll()
            fun refresh() { viewModelScope.launch { sync.sync() } }
        }
        class BookFragment(private val viewModel: BookViewModel) : Fragment() {
            fun show() { println(viewModel.books); viewModel.refresh() }
        }
        """,
        """
        BookFragment.show > BookViewModel.books
        BookFragment.show > BookViewModel.refresh
        BookSync.sync > BookApi.fetch
        BookSync.sync > BookDao.insert
        BookViewModel.books > BookDao.getAll
        BookViewModel.refresh > BookSync.sync
        """,
    )

    /** Like the one before, but what the screens call doesn't go by its own name. */
    fun `test the same through Paging, a use case and an import with another name`() = checkCalls(
        """
        // file: app/Data.kt
        import androidx.paging.*

        interface BookApi { @GET("books") suspend fun fetch(): Int }
        @Entity data class BookEntity(val title: String)
        @Dao interface BookDao {
            @Query("SELECT * FROM BookEntity") fun <caret>getAll(): Flow<List<BookEntity>>
            @Insert suspend fun insert(books: List<BookEntity>)
        }
        class BookSync(private val api: BookApi, private val dao: BookDao) { suspend fun sync() { api.fetch(); dao.insert(emptyList()) } }
        class BookMediator(dao: BookDao, private val sync: BookSync) : RemoteMediator<Int, BookEntity>() {
            val books = dao.getAll()
            override suspend fun load(key: Int?): Boolean { sync.sync(); return true }
        }
        class SyncBooks(dao: BookDao, private val sync: BookSync) {
            val books = dao.getAll()
            suspend operator fun invoke() { sync.sync() }
        }
        object Loader {
            fun books(dao: BookDao) = dao.getAll()
            suspend fun load(sync: BookSync) { sync.sync() }
        }
        // file: app/Ui.kt
        import androidx.paging.*
        import app.Loader.load as loadBooks

        class PagesFragment(private val dao: BookDao, private val sync: BookSync, private val mediator: BookMediator) : Fragment() {
            fun show() { println(mediator.books); Pager(BookMediator(dao, sync)) { TODO() } }
        }
        class SyncFragment(private val syncBooks: SyncBooks) : Fragment() {
            suspend fun show() { println(syncBooks.books); syncBooks() }
        }
        class LoadFragment(private val dao: BookDao, private val sync: BookSync) : Fragment() {
            suspend fun show() { println(Loader.books(dao)); loadBooks(sync) }
        }
        """,
        """
        BookMediator.books > BookDao.getAll
        BookMediator.load > BookSync.sync
        BookSync.sync > BookApi.fetch
        BookSync.sync > BookDao.insert
        LoadFragment.show > Loader.books
        LoadFragment.show > Loader.load
        Loader.books > BookDao.getAll
        Loader.load > BookSync.sync
        PagesFragment.show > BookMediator.books
        PagesFragment.show > BookMediator.load
        SyncBooks.books > BookDao.getAll
        SyncBooks.invoke > BookSync.sync
        SyncFragment.show > SyncBooks.books
        SyncFragment.show > SyncBooks.invoke
        """,
    )

    fun `test it knows which data class is made from which`() {
        val map = draw(
            """
            // file: app/Orders.kt
            data class OrderDto(val title: String)
            @Entity data class OrderRow(val title: String) { fun toOrder(): Order = Order(title) }
            data class Order(val title: String)
            data class Pickup(val order: Order)
            fun OrderDto.toRow() = OrderRow(title)
            fun Order.pickups(): List<Pickup> = listOf(Pickup(this))
            interface OrderApi { @GET("orders") suspend fun fetch(): List<OrderDto> }
            @Dao interface OrderDao { @Query("SELECT * FROM OrderRow") fun getAll(): Flow<List<OrderRow>> }
            class OrderRepository(private val dao: OrderDao, private val api: OrderApi) {
                fun getOrders(): Flow<List<Order>> = dao.getAll().map { rows -> api.fetch(); rows.map { it.toOrder() } }
            }
            class PickupRepository(private val orders: OrderRepository) {
                fun <caret>getPickups(): Flow<List<Pickup>> = orders.getOrders().map { all -> all.map { Pickup(it) } }
            }
            """,
        )
        assertEquals(setOf("app.Order", "app.OrderDto", "app.OrderRow", "app.Pickup"), map.data.map { it.name }.toSet())
        assertEquals(
            setOf(Conversion("app.OrderDto", "app.OrderRow"), Conversion("app.OrderRow", "app.Order")),
            runBlockingMaybeCancellable { conversionsOn(project, map) },
        )
    }

    fun `test with a great many boxes it finds out which repositories ViewModels ask for`() {
        val steps = (1..30).joinToString("\n") { "class Step$it(private val next: ${if (it == 30) "UserRepository" else "Step${it + 1}"}) { fun run$it() = next.${if (it == 30) "getUser" else "run${it + 1}"}() }" }
        fun asked(steps: String, folder: String) = draw(
            """
            // file: $folder/Users.kt
            @Dao interface UserDao { @Query("SELECT 1") fun getUser(): Flow<Int> }
            interface UserRepository { fun getUser(): Flow<Int> }
            class OfflineUserRepository(private val dao: UserDao) : UserRepository { override fun getUser() = dao.getUser() }
            class ProfileViewModel(private val users: UserRepository) : ViewModel() { fun rename() { println(users) } }
            """ + "\n" + steps.prependIndent("            "),
        ).boxes.filter { it.isAskedByViewModels }.map { it.name.substringAfterLast('.') }
        assertEquals(listOf("OfflineUserRepository"), asked(steps.replace("fun run1()", "fun <caret>run1()"), "app"))
        assertEquals("nobody needs to know on a small map", emptyList<String>(), asked("class Step(private val users: UserRepository) { fun <caret>run() = users.getUser() }", "other"))
    }
}
