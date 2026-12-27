package nz.adjmunro.toolbelt.verticalmap

/** Rules 7 and 8: state in a ViewModel, and composables that only take it. */
class StateTest : VerticalMapTestCase() {
    private val loans = """
        // file: app/Loans.kt
        @Dao interface LoanDao { @Query("SELECT 1") fun getAll(): Flow<Int> }
        @Dao interface FineDao { @Query("SELECT 1") fun getAll(): Flow<Int> }
        class LoanRepository(private val dao: LoanDao) { fun getLoans() = dao.getAll() }
        class FineRepository(private val dao: FineDao) { fun getFines() = dao.getAll() }
        class LoanViewModel(private val loans: LoanRepository, private val fines: FineRepository) : ViewModel() {
            private val _uiState = MutableStateFlow(0)
            val uiState = _uiState.asStateFlow()
            private val _fines = MutableLiveData<Int>()
            val fineState: LiveData<Int> = _fines
            private var job: Job? = null
            init { viewModelScope.launch { loans.getLoans().collect { _uiState.value = it } } }
            fun loadFines() { job = viewModelScope.launch { fines.getFines().collect { _fines.postValue(it) } } }
            fun stop() { job?.cancel() }
        }
    """.trimIndent()

    fun `test rule 7 - down from the screen, through state that is written elsewhere`() = check(
        """
        $loans
        class LoanFragment(private val viewModel: LoanViewModel) : Fragment() {
            fun <caret>show() { println(viewModel.uiState.value); viewModel.stop() }
        }
        """,
        """
        start: app.LoanFragment.show

        boxes
        ui      app.LoanFragment : show
        vm      app.LoanViewModel : _uiState, uiState
        middle  app.LoanRepository : getLoans
        end     app.LoanDao : getAll

        arrows
        app.LoanFragment -> app.LoanViewModel
        app.LoanRepository -> app.LoanDao
        app.LoanViewModel -> app.LoanRepository
        """,
    )

    fun `test rule 7 - up from the data, to the screen that reads the state`() = check(
        """
        $loans
        class LoanFragment(private val viewModel: LoanViewModel) : Fragment() { fun show() { println(viewModel.uiState.value) } }
        class FineFragment(private val viewModel: LoanViewModel) : Fragment() { fun show() { viewModel.fineState.observe(this) { } } }
        """.replace("fun getFines()", "fun <caret>getFines()"),
        """
        start: app.FineRepository.getFines

        boxes
        ui      app.FineFragment : show
        vm      app.LoanViewModel : _fines, fineState, loadFines
        middle  app.FineRepository : getFines
        end     app.FineDao : getAll

        arrows
        app.FineFragment -> app.LoanViewModel
        app.FineRepository -> app.FineDao
        app.LoanViewModel -> app.FineRepository
        """,
    )

    fun `test rule 7 - a var and a Compose state are state too`() = check(
        """
        // file: app/Search.kt
        @Dao interface BookDao { @Query("SELECT 1") suspend fun find(text: String): Int }
        class SearchViewModel(private val dao: BookDao) : ViewModel() {
            var results by mutableStateOf(0)
                private set
            private var found = 0
            suspend fun search(text: String) { found = dao.find(text); publish() }
            private fun publish() { results = found }
        }
        class SearchFragment(private val viewModel: SearchViewModel) : Fragment() { fun <caret>show() { println(viewModel.results) } }
        """,
        """
        start: app.SearchFragment.show

        boxes
        ui      app.SearchFragment : show
        vm      app.SearchViewModel : found, publish, results, search
        end     app.BookDao : find

        arrows
        app.SearchFragment -> app.SearchViewModel
        app.SearchViewModel -> app.BookDao
        """,
    )

    fun `test rule 7 - state with a field of its own, and a guard that only its function reads`() = check(
        """
        // file: app/Shelves.kt
        interface ShelfApi { @GET("shelves") suspend fun <caret>count(): Int }
        class ShelfViewModel(private val api: ShelfApi) : ViewModel() {
            private var isLoading = false
            val count: StateFlow<Int>
                field = MutableStateFlow(0)
            val total: StateFlow<Int>
                field = MutableStateFlow(0)
            suspend fun load() {
                if (isLoading) return
                isLoading = true
                val found = api.count()
                count.value = found
                total.update { it + found }
            }
        }
        class CountFragment(private val viewModel: ShelfViewModel) : Fragment() { fun show() { println(viewModel.count.value) } }
        class TotalFragment(private val viewModel: ShelfViewModel) : Fragment() { fun show() { println(viewModel.total.value) } }
        class LoadFragment(private val viewModel: ShelfViewModel) : Fragment() { suspend fun show() { viewModel.load() } }
        """,
        """
        start: app.ShelfApi.count

        boxes
        ui      app.CountFragment : show
        ui      app.LoadFragment : show
        ui      app.TotalFragment : show
        vm      app.ShelfViewModel : count, load, total
        end     app.ShelfApi : count

        arrows
        app.CountFragment -> app.ShelfViewModel
        app.LoadFragment -> app.ShelfViewModel
        app.ShelfViewModel -> app.ShelfApi
        app.TotalFragment -> app.ShelfViewModel
        """,
    )

    fun `test rule 7 - state that a block changes`() = check(
        """
        // file: app/Shelves.kt
        @Dao interface FirstDao { @Query("SELECT 1") suspend fun count(): Int }
        @Dao interface SecondDao { @Query("SELECT 1") suspend fun count(): Int }
        @Dao interface OtherDao { @Query("SELECT 1") suspend fun count(): Int }
        class ShelfViewModel(private val first: FirstDao, private val second: SecondDao, private val other: OtherDao) : ViewModel() {
            private val _state = MutableStateFlow(0)
            val state = _state.asStateFlow()
            private val hidden = MutableStateFlow(0)
            suspend fun loadFirst() { _state.apply { value = first.count() } }
            suspend fun loadSecond() { with(_state) { update { second.count() } } }
            suspend fun loadHidden() { _state.let { hidden.value = other.count() } }
        }
        class ShelfFragment(private val viewModel: ShelfViewModel) : Fragment() { fun <caret>show() { println(viewModel.state.value) } }
        """,
        """
        start: app.ShelfFragment.show

        boxes
        ui      app.ShelfFragment : show
        vm      app.ShelfViewModel : _state, loadFirst, loadSecond, state
        end     app.FirstDao : count
        end     app.SecondDao : count

        arrows
        app.ShelfFragment -> app.ShelfViewModel
        app.ShelfViewModel -> app.FirstDao
        app.ShelfViewModel -> app.SecondDao
        """,
    )

    fun `test rule 7 - whatever only changes the state leads nowhere`() = check(
        """
        // file: app/Shelves.kt
        data class ShelfState(val count: Int = 0, val isOpen: Boolean = false)
        interface ShelfApi { @GET("shelves") suspend fun count(): Int }
        class ShelfViewModel(private val api: ShelfApi) : ViewModel() {
            private val _state = MutableStateFlow(ShelfState())
            val state = _state.asStateFlow()
            suspend fun load() { val count = api.count(); _state.update { it.copy(count = count) } }
            fun close() { _state.update { it.copy(isOpen = false) } }
            fun open() { _state.value = _state.value.copy(isOpen = true) }
        }
        class ShelfFragment(private val viewModel: ShelfViewModel) : Fragment() {
            fun <caret>show() { println(viewModel.state.value); viewModel.close(); viewModel.open() }
        }
        """,
        """
        start: app.ShelfFragment.show

        boxes
        ui      app.ShelfFragment : show
        vm      app.ShelfViewModel : _state, load, state
        end     app.ShelfApi : count

        arrows
        app.ShelfFragment -> app.ShelfViewModel
        app.ShelfViewModel -> app.ShelfApi
        """,
    )

    private val cards = """
        // file: app/Cards.kt
        interface CardApi { @GET("cards") suspend fun renew() }
        class CardViewModel(private val api: CardApi) : ViewModel() {
            init { viewModelScope.launch { api.renew() } }
        }
        @Composable fun CardScreen(viewModel: CardViewModel = hiltViewModel()) { Text(viewModel.toString()) }
        @Composable fun OtherScreen() { Text("") }
        fun NavGraphBuilder.cards() { composable("card") { CardScreen() }; composable("other") { OtherScreen() } }
    """

    fun `test rule 7 - a screen and its ViewModel are joined even if no state links them`() {
        val expected = """
            boxes
            ui      app.CardScreen
            vm      app.CardViewModel
            end     app.CardApi : renew

            arrows
            app.CardScreen ~> app.CardViewModel
            app.CardViewModel -> app.CardApi

            opened by
            app.CardScreen : app.cards
        """.trimIndent()
        val caret = sample(cards)
        val text = String(caret.file.contentsToByteArray())
        assertEquals("start: app.CardApi.renew\n\n$expected", map(Caret(caret.file, text.indexOf("renew()"))).trim())
        assertEquals("start: app.CardScreen\n\n$expected", map(Caret(caret.file, text.indexOf("CardScreen("))).trim())
    }

    fun `test rule 8 - a composable that only takes state follows it to where it is set`() = check(
        """
        $loans
        @Composable fun <caret>LoanRow(loan: Int, onClick: () -> Unit) { Button(onClick) { Text(loan.toString()) } }
        @Composable fun LoanList(count: Int, viewModel: LoanViewModel) { Column { for (loan in listOf(count)) LoanRow(loan, onClick = viewModel::loadFines) } }
        @Composable fun LoanScreen(viewModel: LoanViewModel) {
            val state by viewModel.uiState.collectAsStateWithLifecycle()
            LoanList(state, viewModel)
            Button(onClick = { viewModel.loadFines() }) { }
        }
        fun NavGraphBuilder.loans(viewModel: LoanViewModel) { composable("loans") { LoanScreen(viewModel) } }
        """,
        """
        start: app.LoanRow

        boxes
        ui      app.LoanList
        ui      app.LoanRow
        ui      app.LoanScreen
        vm      app.LoanViewModel : _uiState, uiState
        middle  app.LoanRepository : getLoans
        end     app.LoanDao : getAll

        arrows
        app.LoanList -> app.LoanRow
        app.LoanRepository -> app.LoanDao
        app.LoanScreen -> app.LoanList
        app.LoanScreen -> app.LoanViewModel
        app.LoanViewModel -> app.LoanRepository

        opened by
        app.LoanScreen : app.loans
        """,
    )

    fun `test rule 8 - follows what is passed on, and not what else the screen gets`() = check(
        """
        // file: app/Members.kt
        @Dao interface LoanDao { @Query("SELECT 1") fun count(): Flow<Int> }
        @Dao interface NameDao { @Query("SELECT 1") fun name(): Flow<String> }
        class MemberViewModel(private val loans: LoanDao, private val names: NameDao) : ViewModel() {
            val count = loans.count().stateIn(viewModelScope, SharingStarted.Eagerly, 0)
            val name = names.name().stateIn(viewModelScope, SharingStarted.Eagerly, "")
        }
        @Composable fun <caret>LoanCount(count: Int) { Text(count.toString()) }
        @Composable fun MemberCard(name: String, count: Int) { Text(name); LoanCount(count) }
        @Composable fun MemberScreen(viewModel: MemberViewModel) { MemberCard(viewModel.name.value, viewModel.count.value) }
        fun NavGraphBuilder.member(viewModel: MemberViewModel) { composable("member") { MemberScreen(viewModel) } }
        """,
        """
        start: app.LoanCount

        boxes
        ui      app.LoanCount
        ui      app.MemberCard
        ui      app.MemberScreen
        vm      app.MemberViewModel : count
        end     app.LoanDao : count

        arrows
        app.MemberCard -> app.LoanCount
        app.MemberScreen -> app.MemberCard
        app.MemberScreen -> app.MemberViewModel
        app.MemberViewModel -> app.LoanDao

        opened by
        app.MemberScreen : app.member
        """,
    )

    fun `test rule 8 - a function that draws part of a list counts as UI`() = check(
        """
        $loans
        fun androidx.compose.foundation.lazy.LazyListScope.<caret>loanRows(loan: Int) { item { LoanRow(loan) } }
        @Composable fun LoanRow(loan: Int) { Text(loan.toString()) }
        @Composable fun LoanScreen(viewModel: LoanViewModel) {
            val state by viewModel.uiState.collectAsStateWithLifecycle()
            androidx.compose.foundation.lazy.LazyColumn { loanRows(state) }
        }
        fun NavGraphBuilder.loans(viewModel: LoanViewModel) { composable("loans") { LoanScreen(viewModel) } }
        """,
        """
        start: app.loanRows

        boxes
        ui      app.LoanScreen
        ui      app.loanRows
        vm      app.LoanViewModel : _uiState, uiState
        middle  app.LoanRepository : getLoans
        end     app.LoanDao : getAll

        arrows
        app.LoanRepository -> app.LoanDao
        app.LoanScreen -> app.LoanViewModel
        app.LoanScreen -> app.loanRows
        app.LoanViewModel -> app.LoanRepository

        opened by
        app.LoanScreen : app.loans
        """,
    )

    fun `test rule 8 - state that navigation passes to a screen belongs to that screen`() = check(
        """
        $loans
        @Composable fun <caret>LoanScreen(state: Int) { Text(state.toString()) }
        @Composable fun FineScreen(state: Int?) { Text(state.toString()) }
        @Composable fun AppNavigation(controller: NavController, viewModel: LoanViewModel) {
            NavHost(controller, "loans") {
                composable("loans") {
                    val state by viewModel.uiState.collectAsStateWithLifecycle()
                    LoanScreen(state)
                }
                composable("fines") { FineScreen(viewModel.fineState.value) }
            }
        }
        """,
        """
        start: app.LoanScreen

        boxes
        ui      app.LoanScreen
        vm      app.LoanViewModel : _uiState, uiState
        middle  app.LoanRepository : getLoans
        end     app.LoanDao : getAll

        arrows
        app.LoanRepository -> app.LoanDao
        app.LoanScreen -> app.LoanViewModel
        app.LoanViewModel -> app.LoanRepository

        opened by
        app.LoanScreen : app.AppNavigation
        """,
    )
}
