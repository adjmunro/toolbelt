package nz.adjmunro.toolbelt.verticalmap

/** Rule 10, where DI or a type argument says which of several implementations is meant. */
class InjectionTest : VerticalMapTestCase() {
    private val books = """
        // file: app/Books.kt
        import dagger.multibindings.IntoSet

        interface BookApi { @GET("books") suspend fun getAll(): Int }
        @Dao interface BookDao { @Query("SELECT 1") suspend fun getAll(): Int }
        interface Books { suspend fun getAll(): Int }
        class RemoteBooks @Inject constructor(private val api: BookApi) : Books { override suspend fun getAll() = api.getAll() }
        class LocalBooks @Inject constructor(private val dao: BookDao) : Books { override suspend fun getAll() = dao.getAll() }
    """

    private fun local(viewModel: String, label: String, function: String = "load") = """
        start: app.$viewModel.$function

        boxes
        vm      app.$viewModel : $function
        middle  app.LocalBooks (app.Books) : getAll
        end     app.BookDao : getAll

        arrows
        app.$viewModel -> app.LocalBooks
        app.LocalBooks -> app.BookDao

        labels
        app.LocalBooks : $label
    """

    private val qualified = """
        $books
        @Qualifier annotation class Source(val kind: Kind)
        enum class Kind { REMOTE, LOCAL }
        const val LOCAL = "local"
        @dagger.Module interface BooksModule {
            @dagger.Binds @Named("remote") fun namedRemote(books: RemoteBooks): Books
            @dagger.Binds @Named("local") fun namedLocal(books: LocalBooks): Books
        }
    """

    fun `test a qualifier behind a provider`() = check(
        """
        $qualified
        class BooksViewModel @Inject constructor(@param:Named("local") private val books: Provider<Books>) : ViewModel() {
            suspend fun <caret>load() = books.get().getAll()
        }
        """,
        local("BooksViewModel", "app.BooksModule.namedLocal"),
    )

    fun `test a qualifier behind a lazy value that a block gets`() = check(
        """
        $qualified
        class BooksViewModel @Inject constructor(@param:Named(LOCAL) private val books: Lazy<Books>) : ViewModel() {
            suspend fun <caret>load() = books.value.let { it.getAll() }
        }
        """,
        local("BooksViewModel", "app.BooksModule.namedLocal"),
    )

    fun `test a qualifier of the app's own`() = check(
        """
        $qualified
        @dagger.Module interface SourceModule {
            @dagger.Binds @Source(Kind.LOCAL) fun local(books: LocalBooks): Books
            @dagger.Binds @Source(Kind.REMOTE) fun remote(books: RemoteBooks): Books
        }
        annotation class Slow
        class BooksViewModel @Inject constructor(@param:Slow @param:Source(kind = Kind.LOCAL) private val books: Books) : ViewModel() {
            suspend fun <caret>load() = books.getAll()
        }
        """,
        // The class itself has two definitions.
        local("BooksViewModel", "app.BooksModule.namedLocal\n        app.LocalBooks : app.SourceModule.local"),
    )

    fun `test without a qualifier, it is the definition that has none either`() = check(
        """
        $books
        @dagger.Module interface BooksModule {
            @dagger.Binds @Named("remote") fun remote(books: RemoteBooks): Books
            @dagger.Binds fun local(books: LocalBooks): Books
        }
        class BooksViewModel @Inject constructor(private val books: Books) : ViewModel() { suspend fun <caret>load() = books.getAll() }
        """,
        local("BooksViewModel", "app.BooksModule.local"),
    )

    fun `test a definition that passes on what it gets with a qualifier`() = check(
        """
        $qualified
        class BooksCounter(private val books: Books) { suspend fun <caret>load() = books.getAll() }
        @dagger.Module object CounterModule { @dagger.Provides fun counter(@Named("local") books: Books) = BooksCounter(books) }
        """,
        local("BooksCounter", "app.BooksModule.namedLocal").replace("vm      app.BooksCounter", "middle  app.BooksCounter")
            .replace("labels\n", "labels\n        app.BooksCounter : app.CounterModule.counter\n"),
    )

    /** The other one has no qualifier, so it is what anyone would get who doesn't look where the object is from. */
    private val nearAndFar = """
        $books
        @dagger.Module interface BooksModule {
            @dagger.Binds fun remote(books: RemoteBooks): Books
            @dagger.Binds @Named("local") fun local(books: LocalBooks): Books
        }
    """

    private val throughBaseClasses = """
        $nearAndFar
        abstract class ListViewModel(protected val books: Books) : ViewModel() { suspend fun load() = books.getAll() }
        abstract class SortedViewModel(source: Books, val order: Int) : ListViewModel(source)
        class LocalViewModel @Inject constructor(@Named("local") mine: Books) : SortedViewModel(order = 1, source = mine)
        class FarViewModel @Inject constructor(far: Books) : ListViewModel(far)
        class LocalFragment(private val viewModel: LocalViewModel) : Fragment() { suspend fun show() { viewModel.load() } }
        class FarFragment(private val viewModel: FarViewModel) : Fragment() { suspend fun show() { viewModel.load() } }
    """

    fun `test a qualifier of what a class passes on to the ones above it, down`() = check(
        throughBaseClasses.replace("LocalViewModel) : Fragment() { suspend fun show()", "LocalViewModel) : Fragment() { suspend fun <caret>show()"),
        """
        start: app.LocalFragment.show

        boxes
        ui      app.LocalFragment : show
        vm      app.LocalViewModel : load
        middle  app.LocalBooks (app.Books) : getAll
        end     app.BookDao : getAll

        arrows
        app.LocalBooks -> app.BookDao
        app.LocalFragment -> app.LocalViewModel
        app.LocalViewModel -> app.LocalBooks

        labels
        app.LocalBooks : app.BooksModule.local
        """,
    )

    fun `test a qualifier of what a class passes on to the ones above it, up`() = check(
        throughBaseClasses.replace("suspend fun getAll() = api", "suspend fun <caret>getAll() = api"),
        """
        start: app.RemoteBooks.getAll

        boxes
        ui      app.FarFragment : show
        vm      app.FarViewModel : load
        middle  app.RemoteBooks (app.Books) : getAll
        end     app.BookApi : getAll

        arrows
        app.FarFragment -> app.FarViewModel
        app.FarViewModel -> app.RemoteBooks
        app.RemoteBooks -> app.BookApi

        labels
        app.RemoteBooks : app.BooksModule.remote
        """,
    )

    fun `test an object that is passed on by hand can be any of them`() = check(
        """
        $nearAndFar
        class Loader(private val books: Books) { suspend fun load() = books.getAll() }
        class LocalViewModel @Inject constructor(@Named("local") books: Books) : ViewModel() { private val loader = Loader(books); suspend fun <caret>load() = loader.load() }
        """,
        """
        start: app.LocalViewModel.load

        boxes
        vm      app.LocalViewModel : load
        middle  app.Loader : load
        middle  app.LocalBooks (app.Books) : getAll
        middle  app.RemoteBooks (app.Books) : getAll
        end     app.BookApi : getAll
        end     app.BookDao : getAll

        arrows
        app.Loader -> app.LocalBooks
        app.Loader -> app.RemoteBooks
        app.LocalBooks -> app.BookDao
        app.LocalViewModel -> app.Loader
        app.RemoteBooks -> app.BookApi

        labels
        app.LocalBooks : app.BooksModule.local
        app.RemoteBooks : app.BooksModule.remote
        """,
    )

    private val search = """
        $books
        class EveryBooks @Inject constructor(private val all: Set<@JvmSuppressWildcards Books>) : Books { override suspend fun getAll() = all.sumOf { it.getAll() } }
        @dagger.Module interface SearchModule {
            @dagger.Binds @IntoSet fun remote(books: RemoteBooks): Books
            @dagger.Binds @IntoSet fun local(books: LocalBooks): Books
            @dagger.Binds fun every(books: EveryBooks): Books
        }
    """

    fun `test what is only part of a set is not what a class gets by itself`() = check(
        """
        $search
        class BooksViewModel @Inject constructor(private val books: Books) : ViewModel() { suspend fun <caret>load() = books.getAll() }
        """,
        """
        start: app.BooksViewModel.load

        boxes
        vm      app.BooksViewModel : load
        middle  app.EveryBooks (app.Books) : getAll
        middle  app.LocalBooks (app.Books) : getAll
        middle  app.RemoteBooks (app.Books) : getAll
        end     app.BookApi : getAll
        end     app.BookDao : getAll

        arrows
        app.BooksViewModel -> app.EveryBooks
        app.EveryBooks -> app.LocalBooks
        app.EveryBooks -> app.RemoteBooks
        app.LocalBooks -> app.BookDao
        app.RemoteBooks -> app.BookApi

        labels
        app.EveryBooks : app.SearchModule.every
        app.LocalBooks : app.SearchModule.local
        app.RemoteBooks : app.SearchModule.remote
        """,
    )

    fun `test whoever gets the set has all that is in it, and not the one that stands alone`() = check(
        """
        $search
        class BooksViewModel @Inject constructor(private val all: Set<@JvmSuppressWildcards Books>) : ViewModel() {
            suspend fun <caret>load() { for (books in all) books.getAll() }
        }
        """,
        """
        start: app.BooksViewModel.load

        boxes
        vm      app.BooksViewModel : load
        middle  app.LocalBooks (app.Books) : getAll
        middle  app.RemoteBooks (app.Books) : getAll
        end     app.BookApi : getAll
        end     app.BookDao : getAll

        arrows
        app.BooksViewModel -> app.LocalBooks
        app.BooksViewModel -> app.RemoteBooks
        app.LocalBooks -> app.BookDao
        app.RemoteBooks -> app.BookApi

        labels
        app.LocalBooks : app.SearchModule.local
        app.RemoteBooks : app.SearchModule.remote
        """,
    )

    private val koin = """
        // file: app/Koin.kt
        import org.koin.core.qualifier.named
        import org.koin.dsl.*

        interface BookApi { @GET("books") suspend fun getAll(): Int }
        @Dao interface BookDao { @Query("SELECT 1") suspend fun getAll(): Int }
        interface Books { suspend fun getAll(): Int }
        class RemoteBooks(private val api: BookApi) : Books { override suspend fun getAll() = api.getAll() }
        class LocalBooks(private val dao: BookDao) : Books { override suspend fun getAll() = dao.getAll() }
        class BooksCounter(private val books: Books) { suspend fun <caret>load() = books.getAll() }
        class RemoteCounter(private val books: Books) { suspend fun load() = books.getAll() }
        val local = named("local")
        val booksModule = module {
            single<Books>(named("remote")) { RemoteBooks(get()) }
            single<Books>(local) { LocalBooks(get()) }
            factory { BooksCounter(get(local)) }
            factory { RemoteCounter(books = get(named("remote"))) }
        }
    """

    fun `test Koin - the definition of a class says which one it gets`() = check(
        koin,
        local("BooksCounter", "app.booksModule").replace("vm      app.BooksCounter", "middle  app.BooksCounter")
            .replace("labels\n", "labels\n        app.BooksCounter : app.booksModule\n"),
    )

    fun `test Koin - through a class above, and with the qualifier among the options`() = check(
        """
        ${koin.replace("class BooksCounter(private val books: Books) { suspend fun <caret>load() = books.getAll() }", "abstract class Counter(private val source: Books) { suspend fun load() = source.getAll() }\n        class BooksCounter(books: Books) : Counter(books)")
            .replace("import org.koin.dsl.*", "import org.koin.dsl.*\n        import org.koin.core.module.dsl.*")
            .replace("single<Books>(named(\"remote\")) { RemoteBooks(get()) }", "single { RemoteBooks(get()) } withOptions { named(\"remote\"); bind<Books>() }")
            .replace("single<Books>(local) { LocalBooks(get()) }", "single { LocalBooks(get()) } withOptions { named(\"local\"); bind<Books>() }")}
        class CountFragment(private val counter: BooksCounter) : Fragment() { suspend fun <caret>show() { counter.load() } }
        """,
        """
        start: app.CountFragment.show

        boxes
        ui      app.CountFragment : show
        middle  app.BooksCounter : load
        middle  app.LocalBooks (app.Books) : getAll
        end     app.BookDao : getAll

        arrows
        app.BooksCounter -> app.LocalBooks
        app.CountFragment -> app.BooksCounter
        app.LocalBooks -> app.BookDao

        labels
        app.BooksCounter : app.booksModule
        app.LocalBooks : app.booksModule
        """,
    )

    fun `test Koin - up from one implementation leads only to who gets that`() = check(
        """
        ${koin.replace("<caret>", "").replace("suspend fun getAll() = api", "suspend fun <caret>getAll() = api")}
        class RemoteFragment(private val counter: RemoteCounter) : Fragment() { suspend fun show() { counter.load() } }
        class LocalFragment(private val counter: BooksCounter) : Fragment() { suspend fun show() { counter.load() } }
        """,
        """
        start: app.RemoteBooks.getAll

        boxes
        ui      app.RemoteFragment : show
        middle  app.RemoteBooks (app.Books) : getAll
        middle  app.RemoteCounter : load
        end     app.BookApi : getAll

        arrows
        app.RemoteBooks -> app.BookApi
        app.RemoteCounter -> app.RemoteBooks
        app.RemoteFragment -> app.RemoteCounter

        labels
        app.RemoteBooks : app.booksModule
        app.RemoteCounter : app.booksModule
        """,
    )

    fun `test callers get the wrapper that a definition puts together, and not what is in it`() = check(
        """
        $books
        class CachedBooks(private val remote: RemoteBooks, private val dao: BookDao) : Books { override suspend fun getAll() = dao.getAll() + remote.getAll() }
        @dagger.Module object BooksModule { @dagger.Provides fun books(api: BookApi, dao: BookDao): Books = CachedBooks(RemoteBooks(api), dao) }
        class BooksViewModel(private val books: Books) : ViewModel() { suspend fun <caret>load() = books.getAll() }
        """,
        """
        start: app.BooksViewModel.load

        boxes
        vm      app.BooksViewModel : load
        middle  app.CachedBooks (app.Books) : getAll
        middle  app.RemoteBooks (app.Books) : getAll
        end     app.BookApi : getAll
        end     app.BookDao : getAll

        arrows
        app.BooksViewModel -> app.CachedBooks
        app.CachedBooks -> app.BookDao
        app.CachedBooks -> app.RemoteBooks
        app.RemoteBooks -> app.BookApi

        labels
        app.CachedBooks : app.BooksModule.books
        app.RemoteBooks : app.BooksModule.books
        """,
    )

    fun `test an ordinary class that DI replaces with one below it`() = check(
        """
        $books
        open class Shelf @Inject constructor(private val books: LocalBooks) { open suspend fun count() = books.getAll() }
        class RemoteShelf @Inject constructor(private val far: RemoteBooks, books: LocalBooks) : Shelf(books) { override suspend fun count() = far.getAll() }
        @dagger.Module interface ShelfModule { @dagger.Binds fun shelf(shelf: RemoteShelf): Shelf }
        class ShelfFragment(private val shelf: Shelf) : Fragment() { suspend fun <caret>show() { println(shelf.count()) } }
        """,
        """
        start: app.ShelfFragment.show

        boxes
        ui      app.ShelfFragment : show
        middle  app.RemoteBooks : getAll
        middle  app.RemoteShelf (app.Shelf) : count
        end     app.BookApi : getAll

        arrows
        app.RemoteBooks -> app.BookApi
        app.RemoteShelf -> app.RemoteBooks
        app.ShelfFragment -> app.RemoteShelf

        labels
        app.RemoteShelf : app.ShelfModule.shelf
        """,
    )

    fun `test an ordinary class is itself if DI only replaces it under a qualifier`() = check(
        """
        $books
        open class Shelf @Inject constructor(private val books: LocalBooks) { open suspend fun count() = books.getAll() }
        class RemoteShelf @Inject constructor(private val far: RemoteBooks, books: LocalBooks) : Shelf(books) { override suspend fun count() = far.getAll() }
        @dagger.Module interface ShelfModule { @dagger.Binds @Named("far") fun shelf(shelf: RemoteShelf): Shelf }
        class ShelfViewModel @Inject constructor(private val shelf: Shelf) : ViewModel() { suspend fun <caret>load() = shelf.count() }
        """,
        """
        start: app.ShelfViewModel.load

        boxes
        vm      app.ShelfViewModel : load
        middle  app.LocalBooks : getAll
        middle  app.Shelf : count
        end     app.BookDao : getAll

        arrows
        app.LocalBooks -> app.BookDao
        app.Shelf -> app.LocalBooks
        app.ShelfViewModel -> app.Shelf

        labels
        app.Shelf : app.ShelfModule.shelf
        """,
    )

    fun `test an ordinary class that others extend, but DI knows nothing of, is itself`() = check(
        """
        $books
        open class Shelf(private val books: LocalBooks) { open suspend fun count() = books.getAll() }
        class RemoteShelf(private val far: RemoteBooks, books: LocalBooks) : Shelf(books) { override suspend fun count() = far.getAll() }
        class ShelfFragment(private val shelf: Shelf) : Fragment() { suspend fun <caret>show() { println(shelf.count()) } }
        """,
        """
        start: app.ShelfFragment.show

        boxes
        ui      app.ShelfFragment : show
        middle  app.LocalBooks : getAll
        middle  app.Shelf : count
        end     app.BookDao : getAll

        arrows
        app.LocalBooks -> app.BookDao
        app.Shelf -> app.LocalBooks
        app.ShelfFragment -> app.Shelf
        """,
    )

    private fun generic(repository: String, module: String) = """
        // file: app/Data.kt
        @Dao interface BookDao { @Query("SELECT 1") fun getAll(): Flow<List<Book>> }
        @Dao interface AuthorDao { @Query("SELECT 1") fun getAll(): Flow<List<Author>> }
        data class Book(val id: Int)
        data class Author(val id: Int)
        $repository
        class BookRepository @Inject constructor(private val dao: BookDao) : Repository<Book> { override fun getAll() = dao.getAll() }
        class AuthorRepository @Inject constructor(private val dao: AuthorDao) : Repository<Author> { override fun getAll() = dao.getAll() }
        $module
        // file: app/Ui.kt
        abstract class ListViewModel<T>(private val repository: Repository<T>) : ViewModel() { val state = repository.getAll() }
        class BooksViewModel @Inject constructor(repository: Repository<Book>) : ListViewModel<Book>(repository)
        class AuthorsViewModel @Inject constructor(private val authors: Repository<Author>) : ViewModel() { val state = authors.getAll() }
        class BooksFragment(private val viewModel: BooksViewModel) : Fragment() { fun <caret>show() { println(viewModel.state) } }
        class AuthorsFragment(private val viewModel: AuthorsViewModel) : Fragment() { fun show() { println(viewModel.state) } }
    """

    private val interfaceOfT = "interface Repository<T> { fun getAll(): Flow<List<T>> }"

    private fun bookMap(labels: String) = """
        start: app.BooksFragment.show

        boxes
        ui      app.BooksFragment : show
        vm      app.BooksViewModel : state
        middle  app.BookRepository (app.Repository) : getAll
        end     app.BookDao : getAll

        arrows
        app.BookRepository -> app.BookDao
        app.BooksFragment -> app.BooksViewModel
        app.BooksViewModel -> app.BookRepository
        $labels
        data
        app.Book
    """

    fun `test a generic interface that DI provides twice`() = check(
        generic(
            interfaceOfT,
            """
            @dagger.Module interface DataModule {
                @dagger.Binds fun books(books: BookRepository): Repository<Book>
                @dagger.Binds fun authors(authors: AuthorRepository): Repository<Author>
            }
            """,
        ),
        bookMap("\n        labels\n        app.BookRepository : app.DataModule.books\n"),
    )

    fun `test a generic interface without DI`() = check(generic(interfaceOfT, ""), bookMap(""))

    fun `test a generic interface with an out`() = check(generic(interfaceOfT.replace("<T>", "<out T>"), ""), bookMap(""))

    fun `test a type argument with an out can be one of a class above it`() = check(
        """
        // file: app/Data.kt
        @Dao interface BookDao { @Query("SELECT 1") fun count(): Int }
        open class Item
        class Book : Item()
        interface Shelf<out T : Item> { fun count(): Int }
        class BookShelf(private val dao: BookDao) : Shelf<Book> { override fun count() = dao.count() }
        class ShelfFragment(private val shelf: Shelf<Item>) : Fragment() { fun <caret>show() { println(shelf.count()) } }
        """,
        """
        start: app.ShelfFragment.show

        boxes
        ui      app.ShelfFragment : show
        middle  app.BookShelf (app.Shelf) : count
        end     app.BookDao : count

        arrows
        app.BookShelf -> app.BookDao
        app.ShelfFragment -> app.BookShelf
        """,
    )
}
