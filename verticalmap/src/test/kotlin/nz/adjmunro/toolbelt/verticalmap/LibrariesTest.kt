package nz.adjmunro.toolbelt.verticalmap

/** What each library rule knows, one sample each. The rules for Hilt, Room and Retrofit are in the other tests too. */
class LibrariesTest : VerticalMapTestCase() {
    fun `test Koin - every way to say what provides a type`() = check(
        """
        // file: app/Koin.kt
        import org.koin.compose.viewmodel.koinViewModel
        import org.koin.core.module.dsl.*
        import org.koin.dsl.*

        interface MailApi { @POST("mail") fun send() }
        interface Mail { fun send() }
        class PaperMail(private val api: MailApi) : Mail { override fun send() = api.send() }
        class LoudMail(private val mail: Mail) : Mail { override fun send() { mail.send() } }
        class NoMail(private val api: MailApi) : Mail { override fun send() = api.send() }

        interface Text { fun send() }
        class ShortText(private val api: MailApi) : Text { override fun send() = api.send() }
        class NoText(private val api: MailApi) : Text { override fun send() = api.send() }

        interface Call { fun make() }
        class PhoneCall(private val api: MailApi) : Call { override fun make() = api.send() }
        class NoCall(private val api: MailApi) : Call { override fun make() = api.send() }

        class NoticeViewModel(private val mail: Mail) : ViewModel() { fun remind() { mail.send() } }
        class Notices(private val text: Text, private val call: Call, private val model: NoticeViewModel) { fun send() { text.send(); call.make() } }

        val noticeModule = module {
            single<Mail> { LoudMail(PaperMail(get())) }
            singleOf(::ShortText) { bind<Text>() }
            single { PhoneCall(get()) } bind Call::class
        }
        fun screenModule() = module { viewModelOf(::NoticeViewModel) }

        @Composable fun <caret>NoticeScreen(notices: Notices) {
            val viewModel = koinViewModel<NoticeViewModel>()
            Button(onClick = viewModel::remind) { }
            Button(onClick = { notices.send() }) { }
        }
        """,
        """
        start: app.NoticeScreen

        boxes
        ui      app.NoticeScreen
        vm      app.NoticeViewModel : remind
        middle  app.LoudMail (app.Mail) : send
        middle  app.Notices : send
        middle  app.PaperMail (app.Mail) : send
        middle  app.PhoneCall (app.Call) : make
        middle  app.ShortText (app.Text) : send
        end     app.MailApi : send

        arrows
        app.LoudMail -> app.PaperMail
        app.NoticeScreen -> app.NoticeViewModel
        app.NoticeScreen -> app.Notices
        app.NoticeViewModel -> app.LoudMail
        app.Notices -> app.PhoneCall
        app.Notices -> app.ShortText
        app.PaperMail -> app.MailApi
        app.PhoneCall -> app.MailApi
        app.ShortText -> app.MailApi

        labels
        app.LoudMail : app.noticeModule
        app.NoticeViewModel : app.screenModule
        app.PaperMail : app.noticeModule
        app.PhoneCall : app.noticeModule
        app.ShortText : app.noticeModule
        """,
    )

    fun `test Hilt and Koin - the label is the definition that makes the object`() = check(
        """
        // file: app/Both.kt
        import org.koin.dsl.*

        interface MapApi { @GET("maps") fun getMaps(): Int }
        interface Maps { fun getMaps(): Int }
        class PaperMaps(private val api: MapApi) : Maps { override fun getMaps() = api.getMaps() }
        class OldMaps(private val api: MapApi) : Maps { override fun getMaps() = api.getMaps() }
        val sharedModule = module { single<Maps> { PaperMaps(get()) } }
        @dagger.Module object HiltModule {
            @dagger.Provides fun maps(): Maps = org.koin.java.KoinJavaComponent.get(Maps::class.java)
        }
        class MapCounter(private val maps: Maps) { fun <caret>count() = maps.getMaps() }
        """,
        """
        start: app.MapCounter.count

        boxes
        middle  app.MapCounter : count
        middle  app.PaperMaps (app.Maps) : getMaps
        end     app.MapApi : getMaps

        arrows
        app.MapCounter -> app.PaperMaps
        app.PaperMaps -> app.MapApi

        labels
        app.PaperMaps : app.sharedModule
        """,
    )

    fun `test DI - a class behind an interface with its own annotations, and a definition in a companion object`() = check(
        """
        // file: app/Films.kt
        import io.ktor.client.HttpClient
        import io.ktor.client.request.get

        interface FilmApi { @other.http.GET("films") suspend fun <caret>getFilms() }
        class KtorFilmApi(private val client: HttpClient) : FilmApi { override suspend fun getFilms() { client.get("films") } }
        interface MapApi { @GET("maps") suspend fun getMaps() }
        class NoMaps : MapApi { override suspend fun getMaps() = Unit }
        @dagger.Module abstract class ApiModule {
            companion object {
                @dagger.Provides fun films(client: HttpClient): FilmApi = KtorFilmApi(client)
                @dagger.Provides fun maps(retrofit: retrofit2.Retrofit): MapApi = retrofit.create(MapApi::class.java)
            }
        }
        class Catalogue(private val films: FilmApi, private val maps: MapApi) { suspend fun load() { films.getFilms(); maps.getMaps() } }
        class CatalogueService(private val catalogue: Catalogue) : Service() { suspend fun start() = catalogue.load() }
        """,
        """
        start: app.FilmApi.getFilms

        boxes
        ui      app.CatalogueService : start
        middle  app.Catalogue : load
        end     app.KtorFilmApi (app.FilmApi) : getFilms

        arrows
        app.Catalogue -> app.KtorFilmApi
        app.CatalogueService -> app.Catalogue

        labels
        app.KtorFilmApi : app.ApiModule.Companion.films
        """,
    )

    fun `test DI - what a library makes is the interface itself, whoever else implements it`() = check(
        """
        // file: app/Maps.kt
        interface MapApi { @GET("maps") suspend fun getMaps() }
        class NoMaps : MapApi { override suspend fun getMaps() = Unit }
        @dagger.Module object ApiModule { @dagger.Provides fun maps(retrofit: retrofit2.Retrofit): MapApi = retrofit.create(MapApi::class.java) }
        class Catalogue(private val maps: MapApi) { suspend fun <caret>load() { maps.getMaps() } }
        """,
        """
        start: app.Catalogue.load

        boxes
        middle  app.Catalogue : load
        end     app.MapApi : getMaps

        arrows
        app.Catalogue -> app.MapApi

        labels
        app.MapApi : app.ApiModule.maps
        """,
    )

    fun `test DI - from a definition it starts from what that provides`() = check(
        """
        // file: app/Films.kt
        interface FilmApi { @GET("films") fun getFilms(): Int }
        interface Films { fun getFilms(): Int }
        class OnlineFilms(private val api: FilmApi) : Films { override fun getFilms() = api.getFilms() }
        @dagger.Module interface FilmModule { @dagger.Binds fun <caret>films(films: OnlineFilms): Films }
        """,
        """
        start: app.Films

        boxes
        middle  app.OnlineFilms (app.Films) : getFilms
        end     app.FilmApi : getFilms

        arrows
        app.OnlineFilms -> app.FilmApi

        labels
        app.OnlineFilms : app.FilmModule.films
        """,
    )

    fun `test network - annotations of any library, Ktor, and a class that builds its own Retrofit`() = check(
        """
        // file: app/Network.kt
        import io.ktor.client.HttpClient
        import io.ktor.client.request.*
        import io.ktor.client.statement.*

        interface BookApi { @other.http.GET("books") suspend fun getBooks(): retrofit2.Response<Int> }
        class FilmClient(private val client: HttpClient) { suspend fun getFilms(): HttpResponse = client.get("films") }
        abstract class BaseClient(private val client: HttpClient) { protected suspend fun load(path: String) = client.get(path) }
        class MapClient(client: HttpClient) : BaseClient(client) { suspend fun getMaps() = load("maps") }
        interface GameApi { @GET("games") suspend fun getGames(): Int }
        class GameClient { private val api = retrofit2.Retrofit.Builder().build().create(GameApi::class.java); suspend fun getGames() = api.getGames() }
        class Catalogue(private val books: BookApi, private val films: FilmClient, private val maps: MapClient, private val games: GameClient) {
            suspend fun <caret>load() { books.getBooks().isSuccessful; films.getFilms().body<Int>(); maps.getMaps(); games.getGames() }
        }
        """,
        """
        start: app.Catalogue.load

        boxes
        middle  app.Catalogue : load
        end     app.BookApi : getBooks
        end     app.FilmClient : getFilms
        end     app.GameClient : getGames
        end     app.MapClient : getMaps

        arrows
        app.Catalogue -> app.BookApi
        app.Catalogue -> app.FilmClient
        app.Catalogue -> app.GameClient
        app.Catalogue -> app.MapClient
        """,
    )

    fun `test storage - Room, DataStore and SharedPreferences`() = check(
        """
        // file: app/Storage.kt
        import androidx.datastore.core.DataStore

        @Dao interface BookDao { @Query("SELECT 1") suspend fun count(): Int }
        @Database(entities = []) abstract class LibraryDatabase : RoomDatabase() { abstract fun books(): BookDao }
        class Settings(private val store: DataStore<String>) { suspend fun save() { store.updateData { "" } } }
        class Tokens(private val preferences: SharedPreferences) { fun save() { preferences.edit().putString("a", "b").apply() } }
        class Session(private val database: LibraryDatabase, private val settings: Settings, private val tokens: Tokens) {
            suspend fun <caret>store() { database.withTransaction { database.books().count() }; settings.save(); tokens.save() }
        }
        """,
        """
        start: app.Session.store

        boxes
        middle  app.Session : store
        end     app.BookDao : count
        end     app.Settings : save
        end     app.Tokens : save

        arrows
        app.Session -> app.BookDao
        app.Session -> app.Settings
        app.Session -> app.Tokens
        """,
    )

    fun `test WorkManager - whoever enqueues a worker is joined to it`() = check(
        """
        // file: app/Work.kt
        interface BackupApi { @POST("backup") suspend fun send() }
        class BackupWorker(private val api: BackupApi) : CoroutineWorker() {
            override suspend fun doWork(): Result { api.send(); return Result() }
        }
        class BackupRepository(private val manager: WorkManager) {
            fun <caret>backUp() { manager.enqueue(OneTimeWorkRequestBuilder<BackupWorker>().build()) }
        }
        """,
        """
        start: app.BackupRepository.backUp

        boxes
        ui      app.BackupWorker : doWork
        middle  app.BackupRepository : backUp
        end     app.BackupApi : send

        arrows
        app.BackupRepository ~> app.BackupWorker
        app.BackupWorker -> app.BackupApi
        """,
    )

    private val pages = """
        // file: app/Pages.kt
        import androidx.paging.*

        @Entity class Book(val id: Int)
        interface BookApi { @GET("books") suspend fun page(key: Int): List<Book> }
        @Dao interface BookDao { @Query("SELECT 1") suspend fun getAll(): List<Book>; @Insert suspend fun insert(books: List<Book>) }
        class SearchPages(private val api: BookApi, private val words: String) : PagingSource<Int, Book>() {
            override suspend fun load(key: Int?): List<Book> = api.page(key ?: 0)
        }
        class BookMediator(private val api: BookApi, private val dao: BookDao) : RemoteMediator<Int, Book>() {
            override suspend fun load(key: Int?): Boolean { dao.insert(api.page(key ?: 0)); return true }
        }
        class BookRepository(private val api: BookApi, private val dao: BookDao) {
            fun search(words: String) = Pager { SearchPages(api, words) }.flow
            fun getBooks(source: PagingSource<Int, Book>) = Pager(BookMediator(api, dao)) { source }.flow
        }
        class SearchFragment(private val books: BookRepository) : Fragment() { fun show() { books.search("cats") } }
        class BooksFragment(private val books: BookRepository) : Fragment() { fun show() { books.getBooks(TODO()) } }
    """

    fun `test Paging - whoever makes the source of the pages loads them, down`() = check(
        pages.replace("class BooksFragment(private val books: BookRepository) : Fragment() { fun show()", "class BooksFragment(private val books: BookRepository) : Fragment() { fun <caret>show()"),
        """
        start: app.BooksFragment.show

        boxes
        ui      app.BooksFragment : show
        middle  app.BookMediator : load
        middle  app.BookRepository : getBooks
        end     app.BookApi : page
        end     app.BookDao : insert

        arrows
        app.BookMediator -> app.BookApi
        app.BookMediator -> app.BookDao
        app.BookRepository -> app.BookMediator
        app.BooksFragment -> app.BookRepository

        data
        app.Book
        """,
    )

    fun `test Paging - whoever makes the source of the pages loads them, up`() = check(
        pages.replace("suspend fun page(", "suspend fun <caret>page("),
        """
        start: app.BookApi.page

        boxes
        ui      app.BooksFragment : show
        ui      app.SearchFragment : show
        middle  app.BookMediator : load
        middle  app.BookRepository : getBooks, search
        middle  app.SearchPages : load
        end     app.BookApi : page

        arrows
        app.BookMediator -> app.BookApi
        app.BookRepository -> app.BookMediator
        app.BookRepository -> app.SearchPages
        app.BooksFragment -> app.BookRepository
        app.SearchFragment -> app.BookRepository
        app.SearchPages -> app.BookApi

        data
        app.Book
        """,
    )

    private val application = """
        // file: app/Koin.kt
        import org.koin.dsl.*

        interface BookApi { @GET("books") suspend fun fetch(): Int }
        interface FlagApi { @GET("flags") suspend fun fetch(): Int }
        class BookRepository(api: BookApi, scope: CoroutineScope) {
            init { scope.launch { api.fetch() } }
            fun open() = 1
        }
        class FlagRepository(private val api: FlagApi) { suspend fun refresh() = api.fetch() }
        val booksModule = module { single { BookRepository(get(), get()) } }
        class LibraryApp(private val flags: FlagRepository, private val scope: CoroutineScope) : Application() {
            override fun onCreate() { println(booksModule); scope.launch { flags.refresh() } }
        }
        class BookFragment(private val api: BookApi, private val scope: CoroutineScope) : Fragment() { fun show() { BookRepository(api, scope).open() } }
    """

    fun `test Koin - the Application doesn't use all that its modules make, down`() = check(
        application.replace("override fun onCreate()", "override fun <caret>onCreate()"),
        """
        start: app.LibraryApp.onCreate

        boxes
        ui      app.LibraryApp : onCreate
        middle  app.FlagRepository : refresh
        end     app.FlagApi : fetch

        arrows
        app.FlagRepository -> app.FlagApi
        app.LibraryApp -> app.FlagRepository
        """,
    )

    fun `test Koin - the Application doesn't use all that its modules make, up`() = check(
        application.replace("@GET(\"books\") suspend fun fetch()", "@GET(\"books\") suspend fun <caret>fetch()"),
        """
        start: app.BookApi.fetch

        boxes
        ui      app.BookFragment : show
        middle  app.BookRepository
        end     app.BookApi : fetch

        arrows
        app.BookFragment -> app.BookRepository
        app.BookRepository -> app.BookApi

        labels
        app.BookRepository : app.booksModule
        """,
    )

    /** `createBooks` is for `singleOf`, and none of these says in a way that can be read what it provides. */
    private val unreadable = application.replace(
        "val booksModule = module { single { BookRepository(get(), get()) } }",
        """
        fun createBooks(api: BookApi): BookRepository = BookRepository(api, MainScope())
        val returning = module { single { return@single BookRepository(get(), get()) } }
        val referring = module { singleOf(::createBooks) }
        val lambda = module { single<() -> Int> { { BookRepository(get(), get()).open() } } }
        """.trim(),
    ).replace("println(booksModule)", "println(listOf(returning, referring, lambda))")
        .replace("import org.koin.dsl.*", "import org.koin.core.module.dsl.*\n        import org.koin.dsl.*")

    fun `test Koin - the Application doesn't use what a definition of an unclear type makes, down`() = check(
        unreadable.replace("override fun onCreate()", "override fun <caret>onCreate()"),
        """
        start: app.LibraryApp.onCreate

        boxes
        ui      app.LibraryApp : onCreate
        middle  app.FlagRepository : refresh
        end     app.FlagApi : fetch

        arrows
        app.FlagRepository -> app.FlagApi
        app.LibraryApp -> app.FlagRepository
        """,
    )

    fun `test Koin - a definition of an unclear type isn't a use of what it makes, up`() = check(
        unreadable.replace("@GET(\"books\") suspend fun fetch()", "@GET(\"books\") suspend fun <caret>fetch()"),
        """
        start: app.BookApi.fetch

        boxes
        ui      app.BookFragment : show
        middle  app.BookRepository
        end     app.BookApi : fetch

        arrows
        app.BookFragment -> app.BookRepository
        app.BookRepository -> app.BookApi
        """,
    )

    /** As with a client for the network that reads a token: all that the module makes is of a library. */
    private val tokens = """
        // file: app/Koin.kt
        import io.ktor.client.*
        import org.koin.dsl.*

        fun HttpClient.loadTokens(block: suspend () -> String): HttpClient = this
        @Dao interface TokenDao { @Query("SELECT 1") suspend fun getToken(): String }
        class TokenStore(private val dao: TokenDao) { suspend fun read() = dao.getToken() }
        val networkModule = module { single { HttpClient().loadTokens { get<TokenStore>().read() } } }
        interface FlagApi { @GET("flags") suspend fun fetch(): Int }
        class LibraryApp(private val api: FlagApi) : Application() { override fun onCreate() { println(networkModule); runBlocking { api.fetch() } } }
        class LoginFragment(private val tokens: TokenStore, private val scope: CoroutineScope) : Fragment() { fun show() { scope.launch { tokens.read() } } }
    """

    fun `test Koin - a definition of a library's class isn't a use of what goes into it, down`() = check(
        tokens.replace("fun onCreate", "fun <caret>onCreate"),
        """
        start: app.LibraryApp.onCreate

        boxes
        ui      app.LibraryApp : onCreate
        end     app.FlagApi : fetch

        arrows
        app.LibraryApp -> app.FlagApi
        """,
    )

    fun `test Koin - a definition of a library's class isn't a use of what goes into it, up`() = check(
        tokens.replace("fun getToken", "fun <caret>getToken"),
        """
        start: app.TokenDao.getToken

        boxes
        ui      app.LoginFragment : show
        middle  app.TokenStore : read
        end     app.TokenDao : getToken

        arrows
        app.LoginFragment -> app.TokenStore
        app.TokenStore -> app.TokenDao
        """,
    )

    fun `test Dagger - a definition of a library's class isn't a use of what goes into it`() = check(
        """
        // file: app/Network.kt
        import io.ktor.client.*

        @Dao interface TokenDao { @Query("SELECT 1") suspend fun getToken(): String }
        class TokenStore @Inject constructor(private val dao: TokenDao) { suspend fun read() = dao.getToken() }
        @dagger.Module object NetworkModule {
            @dagger.Provides fun client(tokens: TokenStore): HttpClient = HttpClient().also { runBlocking { tokens.read() } }
        }
        interface FlagApi { @GET("flags") suspend fun fetch(): Int }
        class LibraryApp(private val tokens: TokenStore, private val api: FlagApi) : Application() {
            override fun <caret>onCreate() { NetworkModule.client(tokens); runBlocking { api.fetch() } }
        }
        """,
        """
        start: app.LibraryApp.onCreate

        boxes
        ui      app.LibraryApp : onCreate
        end     app.FlagApi : fetch

        arrows
        app.LibraryApp -> app.FlagApi
        """,
    )

    fun `test Koin - a function with a list's single in the file of a module is no definition`() = check(
        """
        // file: app/Books.kt
        import org.koin.dsl.*

        @Dao interface BookDao { @Query("SELECT 1") fun <caret>getAll(): List<String> }
        class BookRepository(private val dao: BookDao) { fun find(id: String) = dao.getAll().single { it == id } }
        class BookFragment(private val books: BookRepository) : Fragment() { fun show() { books.find("1") } }
        val booksModule = module { single { BookRepository(get()) } }
        """,
        """
        start: app.BookDao.getAll

        boxes
        ui      app.BookFragment : show
        middle  app.BookRepository : find
        end     app.BookDao : getAll

        arrows
        app.BookFragment -> app.BookRepository
        app.BookRepository -> app.BookDao

        labels
        app.BookRepository : app.booksModule
        """,
    )

    fun `test navigation that is generated from an annotation`() = check(
        """
        // file: app/Members.kt
        import codegen.navigation.Destination

        interface MemberApi { @GET("members") suspend fun <caret>getMembers(): Int }
        class MemberViewModel(private val api: MemberApi) : ViewModel() { suspend fun load() = api.getMembers() }
        @Destination @Composable fun MemberScreen(viewModel: MemberViewModel) { LaunchedEffect(1) { viewModel.load() } }
        @Composable fun Showcase(viewModel: MemberViewModel) { MemberScreen(viewModel) }
        object MemberScreenDestination
        class HomeActivity(private val controller: NavController) : Activity() { fun openMembers() { controller.navigate(MemberScreenDestination) } }
        """,
        """
        start: app.MemberApi.getMembers

        boxes
        ui      app.MemberScreen
        vm      app.MemberViewModel : load
        end     app.MemberApi : getMembers

        arrows
        app.MemberScreen -> app.MemberViewModel
        app.MemberViewModel -> app.MemberApi

        opened by
        app.MemberScreen : app.HomeActivity.openMembers
        """,
    )

    fun `test a use case that is called like a function`() = check(
        """
        // file: app/Cases.kt
        interface BookApi { @GET("books") suspend fun getBooks(): Int }
        class GetBooks(private val api: BookApi) { suspend operator fun <caret>invoke() = api.getBooks() }
        data class UseCases(val getBooks: GetBooks)
        // file: app/Calls.kt
        class FirstViewModel(private val getBooks: GetBooks) : ViewModel() { suspend fun load() = getBooks() }
        class SecondViewModel(private val cases: UseCases) : ViewModel() { suspend fun load() = cases.getBooks() }
        class ThirdViewModel(private val getBooks: Lazy<GetBooks>) : ViewModel() { suspend fun load() = getBooks.value() }
        class FirstFragment(private val viewModel: FirstViewModel) : Fragment() { suspend fun show() { viewModel.load() } }
        class SecondFragment(private val viewModel: SecondViewModel) : Fragment() { suspend fun show() { viewModel.load() } }
        class ThirdFragment(private val viewModel: ThirdViewModel) : Fragment() { suspend fun show() { viewModel.load() } }
        """,
        """
        start: app.GetBooks.invoke

        boxes
        ui      app.FirstFragment : show
        ui      app.SecondFragment : show
        ui      app.ThirdFragment : show
        vm      app.FirstViewModel : load
        vm      app.SecondViewModel : load
        vm      app.ThirdViewModel : load
        middle  app.GetBooks : invoke
        end     app.BookApi : getBooks

        arrows
        app.FirstFragment -> app.FirstViewModel
        app.FirstViewModel -> app.GetBooks
        app.GetBooks -> app.BookApi
        app.SecondFragment -> app.SecondViewModel
        app.SecondViewModel -> app.GetBooks
        app.ThirdFragment -> app.ThirdViewModel
        app.ThirdViewModel -> app.GetBooks
        """,
    )
}
