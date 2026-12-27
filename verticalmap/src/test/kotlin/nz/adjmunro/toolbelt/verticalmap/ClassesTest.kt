package nz.adjmunro.toolbelt.verticalmap

/** Rules 9 and 10: which class a call leads to, with base classes, interfaces and dependency injection in between. */
class ClassesTest : VerticalMapTestCase() {
    fun `test rule 9 - state in a base class, written through its helper`() = check(
        """
        // file: app/base/StateViewModel.kt
        abstract class StateViewModel<S>(initial: S) : ViewModel() {
            private val _state = MutableStateFlow(initial)
            val state = _state.asStateFlow()
            protected fun setState(reduce: S.() -> S) { _state.update { it.reduce() } }
        }
        // file: app/Shelves.kt
        import app.base.StateViewModel

        @Dao interface ShelfDao { @Query("SELECT 1") suspend fun getAll(): Int }
        @Dao interface RoomDao { @Query("SELECT 1") suspend fun getAll(): Int }
        class ShelfViewModel(private val dao: ShelfDao) : StateViewModel<Int>(0) {
            suspend fun load() { val shelves = dao.getAll(); setState { shelves } }
        }
        class RoomViewModel(private val dao: RoomDao) : StateViewModel<Int>(0) {
            suspend fun load() { val rooms = dao.getAll(); setState { rooms } }
        }
        class ShelfFragment(private val viewModel: ShelfViewModel) : Fragment() { fun <caret>show() { println(viewModel.state.value) } }
        class RoomFragment(private val viewModel: RoomViewModel) : Fragment() { fun show() { println(viewModel.state.value) } }
        """,
        """
        start: app.ShelfFragment.show

        boxes
        ui      app.ShelfFragment : show
        vm      app.ShelfViewModel : _state, load, setState, state
        end     app.ShelfDao : getAll

        arrows
        app.ShelfFragment -> app.ShelfViewModel
        app.ShelfViewModel -> app.ShelfDao
        """,
    )

    fun `test rule 9 - up through a base class leads to one subclass and not to the others`() = check(
        """
        // file: app/base/StateViewModel.kt
        abstract class StateViewModel<S>(initial: S) : ViewModel() {
            private val _state = MutableStateFlow(initial)
            val state = _state.asStateFlow()
            protected fun setState(reduce: S.() -> S) { _state.update { it.reduce() } }
        }
        // file: app/Shelves.kt
        import app.base.StateViewModel

        @Dao interface ShelfDao { @Query("SELECT 1") suspend fun <caret>getAll(): Int }
        class ShelfViewModel(private val dao: ShelfDao) : StateViewModel<Int>(0) {
            suspend fun load() { val shelves = dao.getAll(); setState { shelves } }
        }
        class RoomViewModel : StateViewModel<Int>(0) { fun load() { setState { 1 } } }
        class ShelfFragment(private val viewModel: ShelfViewModel) : Fragment() { fun show() { println(viewModel.state.value) } }
        class RoomFragment(private val viewModel: RoomViewModel) : Fragment() { fun show() { println(viewModel.state.value) } }
        """,
        """
        start: app.ShelfDao.getAll

        boxes
        ui      app.ShelfFragment : show
        vm      app.ShelfViewModel : _state, load, setState, state
        end     app.ShelfDao : getAll

        arrows
        app.ShelfFragment -> app.ShelfViewModel
        app.ShelfViewModel -> app.ShelfDao
        """,
    )

    fun `test rule 9 - the chores of a base class are not on the map of each screen`() = check(
        """
        // file: app/Base.kt
        @Dao interface VisitDao { @Insert fun insert(visit: Int) }
        @Dao interface BookDao { @Query("SELECT 1") fun getAll(): Int }
        abstract class BaseFragment : Fragment() {
            lateinit var visits: VisitDao
            override fun onViewCreated(view: android.view.View) { visits.insert(1); render() }
            abstract fun render()
        }
        class <caret>BookFragment(private val books: BookDao) : BaseFragment() {
            override fun onViewCreated(view: android.view.View) { super.onViewCreated(view) }
            override fun render() { books.getAll() }
        }
        """,
        """
        start: app.BookFragment

        boxes
        ui      app.BookFragment : onViewCreated, render
        end     app.BookDao : getAll

        arrows
        app.BookFragment -> app.BookDao
        """,
    )

    fun `test rule 9 - up from a chore leads to the base class and not to each screen`() = check(
        """
        // file: app/Base.kt
        @Dao interface VisitDao { @Insert fun <caret>insert(visit: Int) }
        abstract class BaseFragment : Fragment() {
            lateinit var visits: VisitDao
            override fun onViewCreated(view: android.view.View) { visits.insert(1) }
        }
        class BookFragment : BaseFragment() { override fun onViewCreated(view: android.view.View) { super.onViewCreated(view) } }
        class FilmFragment : BaseFragment()
        """,
        """
        start: app.VisitDao.insert

        boxes
        ui      app.BaseFragment : onViewCreated
        end     app.VisitDao : insert

        arrows
        app.BaseFragment -> app.VisitDao
        """,
    )

    fun `test rule 9 - an Android ViewModel that hands its work to a shared one`() = check(
        """
        // file: shared/Shared.kt
        @Dao interface BookDao { @Query("SELECT 1") fun <caret>getAll(): Flow<Int> }
        interface SharedViewModel<S> { val state: StateFlow<S> }
        class BooksSharedViewModel(private val dao: BookDao, private val scope: CoroutineScope) : SharedViewModel<Int> {
            private val _state = MutableStateFlow(0)
            override val state: StateFlow<Int> = _state
            init { scope.launch { dao.getAll().collect { _state.value = it } } }
        }
        class MembersSharedViewModel : SharedViewModel<Int> { override val state: StateFlow<Int> = MutableStateFlow(0) }
        // file: app/Android.kt
        import shared.*

        abstract class HostViewModel<S, T : SharedViewModel<S>>(protected val shared: T) : ViewModel() {
            val state: StateFlow<S> = shared.state
        }
        class BooksViewModel(shared: BooksSharedViewModel) : HostViewModel<Int, BooksSharedViewModel>(shared)
        class MembersViewModel(shared: MembersSharedViewModel) : HostViewModel<Int, MembersSharedViewModel>(shared)
        class BooksFragment(private val viewModel: BooksViewModel) : Fragment() { fun show() { println(viewModel.state.value) } }
        class MembersFragment(private val viewModel: MembersViewModel) : Fragment() { fun show() { println(viewModel.state.value) } }
        """,
        """
        start: shared.BookDao.getAll

        boxes
        ui      app.BooksFragment : show
        vm      app.BooksViewModel : state
        vm      shared.BooksSharedViewModel : _state, state
        end     shared.BookDao : getAll

        arrows
        app.BooksFragment -> app.BooksViewModel
        app.BooksViewModel -> shared.BooksSharedViewModel
        shared.BooksSharedViewModel -> shared.BookDao
        """,
    )

    private val repositories = """
        // file: app/Books.kt
        @Dao interface BookDao { @Query("SELECT 1") fun getAll(): Flow<Int>; @Query("SELECT 2") fun count(): Int }
        @Dao interface LogDao { @Insert fun insert(line: String) }
        interface BookRepository { fun getBooks(): Flow<Int>; fun count(): Int }
        class OfflineBooks(private val dao: BookDao) : BookRepository {
            override fun getBooks() = dao.getAll()
            override fun count() = dao.count()
        }
        class LoggedBooks(private val books: BookRepository, private val log: LogDao) : BookRepository by books {
            override fun getBooks(): Flow<Int> { log.insert("read"); return books.getBooks() }
        }
        class DemoBooks(private val log: LogDao) : BookRepository {
            override fun getBooks(): Flow<Int> { log.insert("demo"); return flowOf(1) }
            override fun count(): Int { log.insert("demo"); return 1 }
        }
    """

    fun `test rule 10 - an interface leads to the class that DI provides`() = check(
        """
        $repositories
        @dagger.Module object DataModule { @dagger.Provides fun books(dao: BookDao): BookRepository = OfflineBooks(dao) }
        class BookCounter(private val books: BookRepository) { fun <caret>count() = books.count() }
        """,
        """
        start: app.BookCounter.count

        boxes
        middle  app.BookCounter : count
        middle  app.OfflineBooks (app.BookRepository) : count
        end     app.BookDao : count

        arrows
        app.BookCounter -> app.OfflineBooks
        app.OfflineBooks -> app.BookDao

        labels
        app.OfflineBooks : app.DataModule.books
        """,
    )

    private val wrapped = """
        $repositories
        @dagger.Module object DataModule {
            @dagger.Provides fun books(dao: BookDao, log: LogDao): BookRepository = LoggedBooks(OfflineBooks(dao), log)
        }
        class BookViewModel(private val books: BookRepository) : ViewModel() {
            val all = books.getBooks()
            val count get() = books.count()
        }
    """

    fun `test rule 10 - callers lead to the wrapper, and only that leads to the inner one`() = check(
        """
        $wrapped
        class BookFragment(private val viewModel: BookViewModel) : Fragment() { fun <caret>show() { println(viewModel.all) } }
        """,
        """
        start: app.BookFragment.show

        boxes
        ui      app.BookFragment : show
        vm      app.BookViewModel : all
        middle  app.LoggedBooks (app.BookRepository) : getBooks
        middle  app.OfflineBooks (app.BookRepository) : getBooks
        end     app.BookDao : getAll
        end     app.LogDao : insert

        arrows
        app.BookFragment -> app.BookViewModel
        app.BookViewModel -> app.LoggedBooks
        app.LoggedBooks -> app.LogDao
        app.LoggedBooks -> app.OfflineBooks
        app.OfflineBooks -> app.BookDao

        labels
        app.LoggedBooks : app.DataModule.books
        app.OfflineBooks : app.DataModule.books
        """,
    )

    fun `test rule 10 - what the wrapper does not override goes straight to the inner one`() = check(
        """
        $wrapped
        class BookFragment(private val viewModel: BookViewModel) : Fragment() { fun show() { println(viewModel.count) } }
        """.replace("fun count(): Int }", "fun <caret>count(): Int }"),
        """
        start: app.BookDao.count

        boxes
        ui      app.BookFragment : show
        vm      app.BookViewModel : count
        middle  app.OfflineBooks (app.BookRepository) : count
        end     app.BookDao : count

        arrows
        app.BookFragment -> app.BookViewModel
        app.BookViewModel -> app.OfflineBooks
        app.OfflineBooks -> app.BookDao

        labels
        app.OfflineBooks : app.DataModule.books
        """,
    )

    fun `test rule 10 - a qualifier says which of two is meant`() = check(
        """
        $repositories
        @dagger.Module interface DataModule {
            @dagger.Binds @Named("offline") fun offline(books: OfflineBooks): BookRepository
            @dagger.Binds @Named("demo") fun demo(books: DemoBooks): BookRepository
        }
        class BookCounter(@param:Named("offline") private val books: BookRepository) { fun <caret>count() = books.count() }
        """,
        """
        start: app.BookCounter.count

        boxes
        middle  app.BookCounter : count
        middle  app.OfflineBooks (app.BookRepository) : count
        end     app.BookDao : count

        arrows
        app.BookCounter -> app.OfflineBooks
        app.OfflineBooks -> app.BookDao

        labels
        app.OfflineBooks : app.DataModule.offline
        """,
    )

    fun `test rule 10 - without DI, all implementations up to three`() = check(
        """
        // file: app/Notices.kt
        interface MailApi { @POST("mail") fun send() }
        interface TextApi { @POST("text") fun send() }
        interface Notice { fun send() }
        class MailNotice(private val api: MailApi) : Notice { override fun send() = api.send() }
        class TextNotice(private val api: TextApi) : Notice { override fun send() = api.send() }
        class NoNotice : Notice { override fun send() = Unit }
        class Reminder(private val notice: Notice) { fun <caret>remind() = notice.send() }
        """,
        """
        start: app.Reminder.remind

        boxes
        middle  app.MailNotice (app.Notice) : send
        middle  app.Reminder : remind
        middle  app.TextNotice (app.Notice) : send
        end     app.MailApi : send
        end     app.TextApi : send

        arrows
        app.MailNotice -> app.MailApi
        app.Reminder -> app.MailNotice
        app.Reminder -> app.TextNotice
        app.TextNotice -> app.TextApi
        """,
    )

    private val syncables = """
        // file: app/Sync.kt
        interface CatalogueApi { @GET("a") suspend fun books(): Int; @GET("b") suspend fun films(): Int; @GET("c") suspend fun maps(): Int; @GET("d") suspend fun games(): Int }
        interface Syncable { suspend fun syncWith(): Int }
        class Books(private val api: CatalogueApi) : Syncable { override suspend fun syncWith() = api.books() }
        class Maps(private val api: CatalogueApi) : Syncable { override suspend fun syncWith() = api.maps() }
        class Games(private val api: CatalogueApi) : Syncable { override suspend fun syncWith() = api.games() }
        interface Synchronizer { suspend fun Syncable.sync() = this@sync.syncWith() }
        class BookWorker(private val books: Books) : CoroutineWorker(), Synchronizer {
            override suspend fun doWork(): Result { books.sync(); return Result() }
        }
        interface FilmSource : Syncable
        class OnlineFilms(private val api: CatalogueApi) : FilmSource { override suspend fun syncWith() = api.films() }
        @dagger.Module interface FilmModule { @dagger.Binds fun films(films: OnlineFilms): FilmSource }
        class FilmWorker(private val films: FilmSource) : CoroutineWorker(), Synchronizer {
            override suspend fun doWork(): Result { films.sync(); return Result() }
        }
        class EveryWorker(private val all: List<Syncable>) : CoroutineWorker() {
            override suspend fun doWork(): Result { all.forEach { it.syncWith() }; return Result() }
        }
    """

    fun `test rule 10 - with more than three, the call above shows which one is meant`() {
        val caret = sample(syncables)
        val text = String(caret.file.contentsToByteArray())
        val boxes = """
            boxes
            ui      app.BookWorker : doWork, sync
            middle  app.Books (app.Syncable) : syncWith
            end     app.CatalogueApi : books

            arrows
            app.BookWorker -> app.Books
            app.Books -> app.CatalogueApi
        """.trimIndent()
        assertEquals("start: app.BookWorker.doWork\n\n$boxes", map(Caret(caret.file, text.indexOf("doWork"))).trim())
        // The interface that the worker names isn't the one with the function.
        assertEquals(
            """
            start: app.FilmWorker.doWork

            boxes
            ui      app.FilmWorker : doWork, sync
            middle  app.OnlineFilms (app.FilmSource) : syncWith
            end     app.CatalogueApi : films

            arrows
            app.FilmWorker -> app.OnlineFilms
            app.OnlineFilms -> app.CatalogueApi

            labels
            app.OnlineFilms : app.FilmModule.films
            """.trimIndent(),
            map(Caret(caret.file, text.lastIndexOf("doWork", text.indexOf("films.sync()")))).trim(),
        )
        // The third worker could mean any of them, so the box says that there may be more.
        assertEquals("start: app.Books.syncWith\n\n$boxes\n\nnotes\napp.Books : Used through app.Syncable", map(Caret(caret.file, text.indexOf("syncWith() = api.books"))).trim())
    }

    fun `test rule 10 - with more than three and nothing to show which, the path stops and says so`() = check(
        syncables.replace("class EveryWorker(private val all: List<Syncable>)", "class <caret>EveryWorker(private val all: List<Syncable>)"),
        """
        start: app.EveryWorker

        boxes
        ui      app.EveryWorker : doWork

        notes
        app.EveryWorker : Used through app.Syncable
        """,
    )

    fun `test rule 10 - many classes that lead nowhere need no note`() = check(
        """
        // file: app/Covers.kt
        interface CoverApi { @GET("cover") suspend fun load(): Int }
        sealed interface Cover { val title: String }
        class Hard : Cover { override val title = "Hard" }
        class Soft : Cover { override val title = "Soft" }
        class Cloth : Cover { override val title = "Cloth" }
        class Leather : Cover { override val title = "Leather" }
        class CoverViewModel(private val api: CoverApi) : ViewModel() { suspend fun load(): Cover { api.load(); return Hard() } }
        class CoverFragment(private val viewModel: CoverViewModel) : Fragment() {
            suspend fun <caret>show() { label(viewModel.load()) }
            private fun label(cover: Cover) = println(cover.title)
        }
        """,
        """
        start: app.CoverFragment.show

        boxes
        ui      app.CoverFragment : show
        vm      app.CoverViewModel : load
        end     app.CoverApi : load

        arrows
        app.CoverFragment -> app.CoverViewModel
        app.CoverViewModel -> app.CoverApi
        """,
    )

    fun `test a service whose state one ViewModel passes on is no ViewModel`() = check(
        """
        // file: app/Network.kt
        interface PingApi { @GET("ping") suspend fun ping(): Boolean }
        class NetworkMonitor(private val api: PingApi, scope: CoroutineScope) {
            private val _isOnline = MutableStateFlow(true)
            val isOnline: StateFlow<Boolean> = _isOnline
            suspend fun <caret>check() { _isOnline.value = api.ping() }
        }
        class HomeViewModel(private val monitor: NetworkMonitor) : ViewModel() {
            val isOnline: StateFlow<Boolean> = monitor.isOnline
            val title: StateFlow<String> = MutableStateFlow("Home")
            suspend fun retry() = monitor.check()
        }
        class HomeFragment(private val viewModel: HomeViewModel) : Fragment() { suspend fun show() { viewModel.retry() } }
        """,
        """
        start: app.NetworkMonitor.check

        boxes
        ui      app.HomeFragment : show
        vm      app.HomeViewModel : retry
        middle  app.NetworkMonitor : check
        end     app.PingApi : ping

        arrows
        app.HomeFragment -> app.HomeViewModel
        app.HomeViewModel -> app.NetworkMonitor
        app.NetworkMonitor -> app.PingApi
        """,
    )

    private fun siblings(helper: String) = """
        // file: app/Cards.kt
        interface CardApi { @GET("a") suspend fun <caret>a(): Int; @GET("b") suspend fun b(): Int }
        $helper
        abstract class Viewer : ViewModel() {
            abstract var current: Deferred<Int>
            fun play() { launchSafely { println(current.await()) } }
            fun runOnThis(block: suspend Viewer.() -> Unit) { viewModelScope.launch { block() } }
        }
        class PreviewViewModel(private val api: CardApi) : Viewer() { override var current: Deferred<Int> = viewModelScope.async { api.a() } }
        class ReviewViewModel(private val api: CardApi) : Viewer() { override var current: Deferred<Int> = viewModelScope.async { api.b() } }
        abstract class ViewerFragment : Fragment() { abstract val model: Viewer; fun click() { model.play() } }
        class PreviewFragment(override val model: PreviewViewModel) : ViewerFragment()
        class ReviewFragment(override val model: ReviewViewModel) : ViewerFragment()
    """

    private val sibling = """
        start: app.CardApi.a

        boxes
        ui      app.PreviewFragment : click
        vm      app.PreviewViewModel (app.Viewer) : current, play
        end     app.CardApi : a

        arrows
        app.PreviewFragment -> app.PreviewViewModel
        app.PreviewViewModel -> app.CardApi
    """

    fun `test rule 9 - in a block with the object as its receiver`() =
        check(siblings("fun <T : ViewModel> T.launchSafely(block: suspend T.() -> Unit) { viewModelScope.launch { block() } }"), sibling)

    fun `test rule 9 - in a block of a function for the base class, which runs it on itself`() =
        check(siblings("fun Viewer.launchSafely(block: suspend Viewer.() -> Unit) { viewModelScope.launch { this@launchSafely.block() } }"), sibling)

    fun `test rule 9 - in a block of a function in the base class, which runs it on itself`() =
        check(siblings("").replace("launchSafely {", "runOnThis {"), sibling)

    fun `test rule 9 - in a block of a function that runs it on another object, that is not this one`() = check(
        siblings("fun Viewer.launchFor(other: Viewer, block: suspend Viewer.() -> Unit) { viewModelScope.launch { other.block() } }")
            .replace("launchSafely {", "launchFor(TODO()) {"),
        """
        start: app.CardApi.a

        boxes
        ui      app.ReviewFragment : click
        vm      app.PreviewViewModel (app.Viewer) : current
        vm      app.ReviewViewModel (app.Viewer) : play
        end     app.CardApi : a

        arrows
        app.PreviewViewModel -> app.CardApi
        app.ReviewFragment -> app.ReviewViewModel
        app.ReviewViewModel -> app.PreviewViewModel
        """,
    )

    private fun byAnotherName(body: String) = check(siblings("").replace("launchSafely { println(current.await()) }", body), sibling)

    fun `test rule 9 - by the parameter of a block, whether it has a name or not`() =
        byAnotherName("this.also { viewer -> viewer.let { viewModelScope.launch { println(it.current.await()) } } }")

    fun `test rule 9 - by a variable that is only another name for the object`() =
        byAnotherName("val self = this; viewModelScope.launch { println(self.current.await()) }")

    fun `test rule 9 - in a block that gets the object from with`() =
        check(siblings("").replace("launchSafely { println(current.await()) }", "viewModelScope.launch { with(this@Viewer) { println(current.await()) } }"), sibling)

    private val users = """
        // file: app/Users.kt
        interface UserApi { @GET("me") suspend fun <caret>me(): Int }
        class UserRepository(private val api: UserApi) {
            private val _user = MutableStateFlow(0)
            val user: StateFlow<Int> = _user.asStateFlow()
            suspend fun refresh() { _user.value = api.me() }
        }
        class UserViewModel(private val users: UserRepository) : ViewModel() { val state = users.user }
    """

    fun `test a repository with state is no ViewModel, though one only passes that on`() = check(
        """
        $users
        class RefreshUser(private val users: UserRepository) { suspend operator fun invoke() = users.refresh() }
        class SettingsViewModel(private val refreshUser: RefreshUser) : ViewModel() { suspend fun reload() { refreshUser() } }
        class SettingsFragment(private val viewModel: SettingsViewModel) : Fragment() { suspend fun show() { viewModel.reload() } }
        """,
        """
        start: app.UserApi.me

        boxes
        ui      app.SettingsFragment : show
        vm      app.SettingsViewModel : reload
        middle  app.RefreshUser : invoke
        middle  app.UserRepository : refresh
        end     app.UserApi : me

        arrows
        app.RefreshUser -> app.UserRepository
        app.SettingsFragment -> app.SettingsViewModel
        app.SettingsViewModel -> app.RefreshUser
        app.UserRepository -> app.UserApi
        """,
    )

    fun `test a repository whose state two ViewModels pass on is no ViewModel`() = check(
        """
        $users
        class HomeViewModel(private val users: UserRepository) : ViewModel() { val state = users.user; suspend fun load() { users.refresh() } }
        class HomeFragment(private val viewModel: HomeViewModel) : Fragment() { suspend fun show() { viewModel.load() } }
        """,
        """
        start: app.UserApi.me

        boxes
        ui      app.HomeFragment : show
        vm      app.HomeViewModel : load
        middle  app.UserRepository : refresh
        end     app.UserApi : me

        arrows
        app.HomeFragment -> app.HomeViewModel
        app.HomeViewModel -> app.UserRepository
        app.UserRepository -> app.UserApi
        """,
    )

    fun `test a shared ViewModel is still one if DI names it, or a screen what is in it`() = check(
        """
        // file: shared/Shared.kt
        @Dao interface BookDao { @Query("SELECT 1") fun <caret>getAll(): Flow<Int> }
        class SharedBooks(private val dao: BookDao, private val scope: CoroutineScope) {
            class State(val count: Int)
            private val _state = MutableStateFlow(State(0))
            val state: StateFlow<State> = _state
            init { scope.launch { dao.getAll().collect { _state.value = State(it) } } }
        }
        @dagger.Module object SharedModule { @dagger.Provides fun books(dao: BookDao, scope: CoroutineScope) = SharedBooks(dao, scope) }
        // file: app/Android.kt
        import shared.*

        class BooksViewModel(private val shared: SharedBooks) : ViewModel() { val state: StateFlow<SharedBooks.State> = shared.state }
        class BooksFragment(private val viewModel: BooksViewModel) : Fragment() {
            fun show() { draw(viewModel.state.value) }
            private fun draw(state: SharedBooks.State) { println(state.count) }
        }
        """,
        """
        start: shared.BookDao.getAll

        boxes
        ui      app.BooksFragment : show
        vm      app.BooksViewModel : state
        vm      shared.SharedBooks : _state, state
        end     shared.BookDao : getAll

        arrows
        app.BooksFragment -> app.BooksViewModel
        app.BooksViewModel -> shared.SharedBooks
        shared.SharedBooks -> shared.BookDao

        labels
        shared.SharedBooks : shared.SharedModule.books
        """,
    )

    private val sharedBooks = """
        // file: shared/Shared.kt
        @Dao interface BookDao { @Query("SELECT 1") fun <caret>getAll(): Flow<Int> }
        class SharedBooks(private val dao: BookDao, private val scope: CoroutineScope) {
            private val _state = MutableStateFlow(0)
            val state: StateFlow<Int> = _state
            init { scope.launch { dao.getAll().collect { _state.value = it } } }
        }
        // file: app/Android.kt
        import shared.*

        class BooksViewModel(private val shared: SharedBooks) : ViewModel() { val state: StateFlow<Int> = shared.state }
        class BooksFragment(private val viewModel: BooksViewModel) : Fragment() { fun show() { println(viewModel.state.value) } }
    """

    private fun sharedMap(part: String) = """
        start: shared.BookDao.getAll

        boxes
        ui      app.BooksFragment : show
        vm      app.BooksViewModel : state
        $part  shared.SharedBooks : _state, state
        end     shared.BookDao : getAll

        arrows
        app.BooksFragment -> app.BooksViewModel
        app.BooksViewModel -> shared.SharedBooks
        shared.SharedBooks -> shared.BookDao
    """

    fun `test a shared ViewModel is still one if a function makes it, or a composable shows it`() = check(
        """
        $sharedBooks
        fun makeBooks(dao: BookDao, scope: CoroutineScope) = SharedBooks(dao, scope)
        @Composable fun BooksContent(books: SharedBooks) { val state by books.state.collectAsStateWithLifecycle(); Text(state.toString()) }
        """,
        sharedMap("vm    "),
    )

    fun `test a class that keeps a shared ViewModel cuts off no path to it`() =
        check("$sharedBooks\n        class Container(dao: BookDao, scope: CoroutineScope) { val books = SharedBooks(dao, scope) }", sharedMap("middle"))

    // A function that makes it is all that is left to tell, and a shared ViewModel can have one too. So the column is wrong.
    private val refreshed = """
        $users
        suspend fun refreshUser(api: UserApi) = UserRepository(api).refresh()
        class SettingsViewModel(private val api: UserApi) : ViewModel() { suspend fun reload() { refreshUser(api) } }
        class SettingsFragment(private val viewModel: SettingsViewModel) : Fragment() { suspend fun show() { viewModel.reload() } }
    """

    private val refreshedMap = """
        boxes
        ui      app.SettingsFragment : show
        vm      app.SettingsViewModel : reload
        vm      app.UserRepository : refresh
        middle  app.refreshUser
        end     app.UserApi : me

        arrows
        app.SettingsFragment -> app.SettingsViewModel
        app.SettingsViewModel -> app.refreshUser
        app.UserRepository -> app.UserApi
        app.refreshUser -> app.UserRepository
    """

    fun `test a path through a repository that looks like a shared ViewModel, down`() = check(
        refreshed.replace("<caret>", "").replace("suspend fun show()", "suspend fun <caret>show()"),
        "        start: app.SettingsFragment.show\n$refreshedMap",
    )

    fun `test a path through a repository that looks like a shared ViewModel, up`() = check(refreshed, "        start: app.UserApi.me\n$refreshedMap")

    fun `test a repository with state, used by its interface, is no ViewModel`() = check(
        """
        // file: app/Users.kt
        interface UserApi { @GET("me") suspend fun <caret>me(): Int }
        interface Refreshable { suspend fun refresh() }
        class UserRepository(private val api: UserApi) : Refreshable {
            private val _user = MutableStateFlow(0)
            val user: StateFlow<Int> = _user.asStateFlow()
            override suspend fun refresh() { _user.value = api.me() }
        }
        class RefreshAll(private val one: Refreshable) { suspend operator fun invoke() = one.refresh() }
        class UserViewModel(private val users: UserRepository) : ViewModel() { val state = users.user }
        class UserFragment(private val viewModel: UserViewModel) : Fragment() { fun show() { println(viewModel.state.value) } }
        class SettingsViewModel(private val refreshAll: RefreshAll) : ViewModel() { suspend fun reload() { refreshAll() } }
        class SettingsFragment(private val viewModel: SettingsViewModel) : Fragment() { suspend fun show() { viewModel.reload() } }
        @dagger.Module interface UserModule { @dagger.Binds fun refreshable(users: UserRepository): Refreshable }
        """,
        """
        start: app.UserApi.me

        boxes
        ui      app.SettingsFragment : show
        ui      app.UserFragment : show
        vm      app.SettingsViewModel : reload
        vm      app.UserViewModel : state
        middle  app.RefreshAll : invoke
        middle  app.UserRepository (app.Refreshable) : _user, refresh, user
        end     app.UserApi : me

        arrows
        app.RefreshAll -> app.UserRepository
        app.SettingsFragment -> app.SettingsViewModel
        app.SettingsViewModel -> app.RefreshAll
        app.UserFragment -> app.UserViewModel
        app.UserRepository -> app.UserApi
        app.UserViewModel -> app.UserRepository

        labels
        app.UserRepository : app.UserModule.refreshable
        """,
    )

    fun `test a function that is handed on with by, called on the wrapper itself`() = check(
        """
        // file: app/Maps.kt
        interface MapApi { @GET("maps") fun getMaps(): Int }
        interface Maps { fun getMaps(): Int }
        class OnlineMaps(private val api: MapApi) : Maps { override fun getMaps() = api.getMaps() }
        class CachedMaps(private val maps: OnlineMaps) : Maps by maps { fun forget() = Unit }
        class MapCounter(private val maps: CachedMaps) { fun <caret>count() = maps.getMaps() }
        """,
        """
        start: app.MapCounter.count

        boxes
        middle  app.MapCounter : count
        middle  app.OnlineMaps : getMaps
        end     app.MapApi : getMaps

        arrows
        app.MapCounter -> app.OnlineMaps
        app.OnlineMaps -> app.MapApi
        """,
    )

    fun `test of two functions with one name, only the one at the caret counts`() = check(
        """
        // file: app/Search.kt
        interface SearchApi { @GET("a") fun find(text: String): Int; @GET("b") fun find(id: Int): Int }
        class Search(private val api: SearchApi) {
            fun find(text: String) = api.find(text)
            fun <caret>find(id: Int) = api.find(id)
        }
        class TextFragment(private val search: Search) : Fragment() { fun show() { search.find("Emma") } }
        class NumberFragment(private val search: Search) : Fragment() { fun show() { search.find(1) } }
        """,
        """
        start: app.Search.find

        boxes
        ui      app.NumberFragment : show
        middle  app.Search : find
        end     app.SearchApi : find

        arrows
        app.NumberFragment -> app.Search
        app.Search -> app.SearchApi
        """,
    )

    fun `test the entries of an enum share its box`() = check(
        """
        // file: app/Sort.kt
        interface SortApi { @GET("title") fun byTitle(): Int; @GET("author") fun byAuthor(): Int }
        enum class Sort {
            TITLE { override fun load(api: SortApi) = api.byTitle() },
            AUTHOR { override fun load(api: SortApi) = api.byAuthor() },
            NONE { override fun load(api: SortApi) = 0 };
            abstract fun load(api: SortApi): Int
        }
        class SortedBooks(private val api: SortApi) { fun <caret>load(sort: Sort) = sort.load(api) }
        """,
        """
        start: app.SortedBooks.load

        boxes
        middle  app.Sort : load
        middle  app.SortedBooks : load
        end     app.SortApi : byAuthor, byTitle

        arrows
        app.Sort -> app.SortApi
        app.SortedBooks -> app.Sort
        """,
    )

    fun `test an enum with an interface is one implementation, and its entries are values`() = check(
        """
        // file: app/Genres.kt
        interface GenreApi { @GET("books") fun books(): Int; @GET("title") fun title(): Int }
        lateinit var genres: GenreApi
        fun title() = genres.title()
        interface Filter { fun count(): Int }
        enum class Genre(val title: Int) : Filter {
            CRIME(title()) { override fun count() = genres.books() },
            POETRY(title()) { override fun count() = genres.books() },
            HISTORY(title()) { override fun count() = genres.books() },
            TRAVEL(title()) { override fun count() = genres.books() }
        }
        class Counter { fun <caret>count(filter: Filter?) = (filter ?: Genre.CRIME).count() }
        """,
        """
        start: app.Counter.count

        boxes
        middle  app.Counter : count
        middle  app.Genre (app.Filter) : count
        end     app.GenreApi : books

        arrows
        app.Counter -> app.Genre
        app.Genre -> app.GenreApi
        """,
    )

    fun `test a property with a function in it`() = check(
        """
        // file: app/Accept.kt
        interface HoldApi { @POST("hold") fun hold() }
        class HoldViewModel(private val api: HoldApi) : ViewModel() {
            val accept: (Int) -> Unit = { api.hold() }
            private val again: () -> Unit = { accept(1) }
            fun retry() = again()
        }
        class HoldFragment(private val viewModel: HoldViewModel) : Fragment() { fun <caret>show() { viewModel.accept(1); viewModel.retry() } }
        """,
        """
        start: app.HoldFragment.show

        boxes
        ui      app.HoldFragment : show
        vm      app.HoldViewModel : accept, again, retry
        end     app.HoldApi : hold

        arrows
        app.HoldFragment -> app.HoldViewModel
        app.HoldViewModel -> app.HoldApi
        """,
    )

    fun `test a function that takes an interface, with a default value`() = check(
        """
        // file: app/Rooms.kt
        interface RoomApi { @GET("rooms") fun <caret>getRooms(): Int }
        interface Rooms { fun load() }
        class RoomsViewModel(private val api: RoomApi) : ViewModel(), Rooms { override fun load() { api.getRooms() } }
        @Composable fun RoomScreen(rooms: Rooms = hiltViewModel<RoomsViewModel>()) { LaunchedEffect(1) { rooms.load() } }
        fun NavGraphBuilder.rooms() { composable("rooms") { RoomScreen() } }
        """,
        """
        start: app.RoomApi.getRooms

        boxes
        ui      app.RoomScreen
        vm      app.RoomsViewModel (app.Rooms) : load
        end     app.RoomApi : getRooms

        arrows
        app.RoomScreen -> app.RoomsViewModel
        app.RoomsViewModel -> app.RoomApi

        opened by
        app.RoomScreen : app.rooms
        """,
    )

    fun `test two wrappers that each get the other come to an end`() = check(
        """
        // file: app/Wrappers.kt
        interface Games { fun getGames(): Int }
        class LoudGames(private val games: Games) : Games by games
        class QuietGames(private val games: Games) : Games by games
        @dagger.Module interface GameModule {
            @dagger.Binds @Named("loud") fun loud(games: LoudGames): Games
            @dagger.Binds @Named("quiet") fun quiet(games: QuietGames): Games
        }
        class GameCounter(private val games: Games) { fun <caret>count() = games.getGames() }
        """,
        """
        start: app.GameCounter.count

        boxes
        middle  app.GameCounter : count
        """,
    )

    fun `test the caret in an annotation or a comment means the function below`() = check(
        """
        // file: app/Notes.kt
        class Notes {
            /** Says <caret>hello. */
            fun greet() = shout()
            private fun shout() = Unit
        }
        """,
        """
        start: app.Notes.greet

        boxes
        middle  app.Notes : greet, shout
        """,
    )

    fun `test from a function of the interface, to the class that has it`() = check(
        wrapped.replace("interface BookRepository { fun getBooks(): Flow<Int>; fun count(): Int }", "interface BookRepository { fun getBooks(): Flow<Int>; fun <caret>count(): Int }"),
        """
        start: app.BookRepository.count

        boxes
        middle  app.OfflineBooks (app.BookRepository) : count
        end     app.BookDao : count

        arrows
        app.OfflineBooks -> app.BookDao

        labels
        app.OfflineBooks : app.DataModule.books
        """,
    )

    fun `test from a function of the interface with a default value`() = check(
        """
        // file: app/Films.kt
        interface FilmApi { @GET("films") suspend fun load(limit: Int): Int }
        interface FilmSource { suspend fun <caret>getFilms(limit: Int = 10): Int }
        class OnlineFilms(private val api: FilmApi) : FilmSource { override suspend fun getFilms(limit: Int) = api.load(limit) }
        class FilmFragment(private val source: FilmSource) : Fragment() { suspend fun show() { source.getFilms() } }
        """,
        """
        start: app.FilmSource.getFilms

        boxes
        ui      app.FilmFragment : show
        middle  app.OnlineFilms (app.FilmSource) : getFilms
        end     app.FilmApi : load

        arrows
        app.FilmFragment -> app.OnlineFilms
        app.OnlineFilms -> app.FilmApi
        """,
    )

    fun `test from a class, without what only helps its other functions`() = check(
        """
        // file: app/Films.kt
        interface FilmApi { @GET("films") suspend fun load(): Int }
        class <caret>FilmRepository(private val api: FilmApi) {
            private val latest = MutableStateFlow(0)
            suspend fun getFilms(): Int { if (latest.value == 0) latest.value = fetch(); return latest.value }
            fun count() = latest.value
            private suspend fun fetch() = api.load()
        }
        class FilmFragment(private val films: FilmRepository) : Fragment() { suspend fun show() { films.getFilms(); films.count() } }
        """,
        """
        start: app.FilmRepository

        boxes
        ui      app.FilmFragment : show
        middle  app.FilmRepository : count, fetch, getFilms
        end     app.FilmApi : load

        arrows
        app.FilmFragment -> app.FilmRepository
        app.FilmRepository -> app.FilmApi
        """,
    )

    fun `test from the interface itself, to the wrapper and what it wraps`() = check(
        wrapped.replace("interface BookRepository {", "interface <caret>BookRepository {"),
        """
        start: app.BookRepository

        boxes
        middle  app.LoggedBooks (app.BookRepository) : getBooks
        middle  app.OfflineBooks (app.BookRepository) : count, getBooks
        end     app.BookDao : count, getAll
        end     app.LogDao : insert

        arrows
        app.LoggedBooks -> app.LogDao
        app.LoggedBooks -> app.OfflineBooks
        app.OfflineBooks -> app.BookDao

        labels
        app.LoggedBooks : app.DataModule.books
        app.OfflineBooks : app.DataModule.books
        """,
    )

    private val aliases = """
        // file: app/Books.kt
        @Dao interface BookDao { @Query("SELECT 1") fun getAll(): Flow<Int> }
        interface Store<T> { fun getBooks(): Flow<T> }
        typealias BookStore = Store<Int>
        typealias AnyStore = BookStore
        class RoomStore(private val dao: BookDao) : AnyStore { override fun getBooks() = dao.getAll() }
        class GetBooks(private val store: BookStore) { operator fun invoke() = store.getBooks() }
        typealias BooksUseCase = GetBooks
        class BooksViewModel(getBooks: BooksUseCase) : ViewModel() { val books = getBooks() }
        class BooksFragment(private val viewModel: BooksViewModel) : Fragment() { fun show() { println(viewModel.books) } }
    """

    private val aliasMap = """
        boxes
        ui      app.BooksFragment : show
        vm      app.BooksViewModel : books
        middle  app.GetBooks : invoke
        middle  app.RoomStore (app.Store) : getBooks
        end     app.BookDao : getAll

        arrows
        app.BooksFragment -> app.BooksViewModel
        app.BooksViewModel -> app.GetBooks
        app.GetBooks -> app.RoomStore
        app.RoomStore -> app.BookDao
    """

    fun `test classes that go by a type alias, down`() =
        check(aliases.replace("fun show()", "fun <caret>show()"), "        start: app.BooksFragment.show\n$aliasMap")

    fun `test classes that go by a type alias, up`() =
        check(aliases.replace("fun getAll()", "fun <caret>getAll()"), "        start: app.BookDao.getAll\n$aliasMap")

    fun `test a function that is imported under another name`() = check(
        """
        // file: app/data/Loans.kt
        interface LoanApi { @GET("loans") fun load(): Int }
        fun <caret>load(api: LoanApi) = api.load()
        // file: app/ui/LoanFragment.kt
        import app.data.LoanApi
        import app.data.load as loadLoans

        class LoanFragment(private val api: LoanApi) : Fragment() { fun show() { loadLoans(api) } }
        """,
        """
        start: app.data.load

        boxes
        ui      app.ui.LoanFragment : show
        middle  app.data.load
        end     app.data.LoanApi : load

        arrows
        app.data.load -> app.data.LoanApi
        app.ui.LoanFragment -> app.data.load
        """,
    )
}
