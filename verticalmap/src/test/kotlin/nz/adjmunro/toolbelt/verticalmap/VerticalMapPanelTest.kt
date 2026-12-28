package nz.adjmunro.toolbelt.verticalmap

import com.intellij.ide.DataManager
import com.intellij.ide.impl.HeadlessDataManager
import com.intellij.ide.ui.LafManager
import com.intellij.ide.ui.LafManagerListener
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.CommonShortcuts
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.KeyboardShortcut
import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileNavigator
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.keymap.KeymapManager
import com.intellij.openapi.util.SystemInfoRt
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.testFramework.DumbModeTestUtils
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.testFramework.fixtures.DefaultLightProjectDescriptor
import com.intellij.testFramework.replaceService
import com.intellij.toolWindow.ToolWindowHeadlessManagerImpl
import com.intellij.ui.components.ZoomableViewport
import com.intellij.ui.speedSearch.SpeedSearchSupply
import com.intellij.util.ui.JBUI
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import nz.adjmunro.toolbelt.canvas.MapView
import nz.adjmunro.toolbelt.core.ToolbeltSettings
import nz.adjmunro.toolbelt.verticalmap.picture.ItemKind
import nz.adjmunro.toolbelt.verticalmap.picture.PictureItem
import java.awt.Dimension
import java.awt.Point
import java.awt.datatransfer.DataFlavor
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import java.awt.geom.Point2D
import javax.swing.KeyStroke
import javax.swing.SwingUtilities
import javax.swing.UIManager
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/** The tool window with real code behind it: what it opens, how it keeps up, and what it says. */
class VerticalMapPanelTest : BasePlatformTestCase() {
    private lateinit var toolWindow: ToolWindow
    private lateinit var panel: VerticalMapPanel
    private val canvas get() = panel.canvas

    /** What the IDE was asked to open, and whether to give its editor the focus. */
    private val asked = ArrayList<Pair<String, Boolean>>()

    override fun getProjectDescriptor(): DefaultLightProjectDescriptor = SampleProjectDescriptor

    override fun setUp() {
        super.setUp()
        val real = FileNavigator.getInstance()
        ApplicationManager.getApplication().replaceService(FileNavigator::class.java, object : FileNavigator by real {
            override fun navigate(descriptor: OpenFileDescriptor, requestFocus: Boolean) {
                val document = FileDocumentManager.getInstance().getDocument(descriptor.file)!!
                val line = document.getLineNumber(descriptor.offset)
                asked += document.text.lines()[line].trim() to requestFocus
                real.navigate(descriptor, requestFocus)
            }
        }, testRootDisposable)
        HeadlessDataManager.fallbackToProductionDataManager(testRootDisposable)
        toolWindow = (ToolWindowManager.getInstance(project) as ToolWindowHeadlessManagerImpl).doRegisterToolWindow(VerticalMapToolWindowFactory.ID)
        VerticalMapToolWindowFactory().createToolWindowContent(project, toolWindow)
        panel = VerticalMapToolWindowFactory.panelOf(project)!!
        panel.isInSight = { true }
        canvas.size = Dimension(1600, 500)

        file(
            "app/Data.kt",
            """
            @androidx.room.Entity data class BookEntity(val title: String)
            data class Book(val title: String)
            fun BookEntity.toBook() = Book(title)
            @androidx.room.Dao interface BookDao {
                @androidx.room.Query("SELECT 1") fun getAll(): List<BookEntity>
                @androidx.room.Insert fun insert(book: BookEntity)
            }
            interface BookRepository {
                fun getBooks(): List<Book>
                fun addBook(title: String)
            }
            class OfflineBookRepository(private val dao: BookDao) : BookRepository {
                override fun getBooks(): List<Book> = dao.getAll().map { it.toBook() }
                override fun addBook(title: String) = dao.insert(BookEntity(title))
            }
            @dagger.Module interface DataModule {
                @dagger.Binds fun bindsBooks(books: OfflineBookRepository): BookRepository
            }
            """,
        )
        file(
            "app/Ui.kt",
            """
            class BookViewModel(private val repository: BookRepository) : androidx.lifecycle.ViewModel() {
                fun books() = repository.getBooks()
                fun add() = repository.addBook("New")
            }
            class BookFragment(private val viewModel: BookViewModel) : androidx.fragment.app.Fragment() {
                fun show() { println(viewModel.books()) }
                fun press() { viewModel.add() }
            }
            """,
        )
        IndexingTestUtil.waitUntilIndexesAreReady(project)
    }

    override fun tearDown() {
        try {
            toolWindow.contentManager.removeAllContents(true)
            ToolbeltSettings.getInstance().loadState(ToolbeltSettings.Data())
            FileEditorManager.getInstance(project).run { openFiles.forEach(::closeFile) }
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    // Starting

    fun `test Show Vertical Map draws the map of what the caret is in`() {
        show("getBooks(): List<Book>\n")
        assertEquals("app.BookRepository.getBooks", panel.map!!.start)
        assertEquals(setOf("BookDao", "OfflineBookRepository", "BookViewModel", "BookFragment"), boxes())
        assertTrue(lines().containsAll(listOf("getAll()", "getBooks()", "books()", "show()", "[DataModule]", "BookRepository", "BookEntity", "Book")))
        assertEquals("nothing to say", "", said())
    }

    fun `test it is only there for Kotlin files, and while the feature is on`() {
        myFixture.configureByText("notes.txt", "Book")
        assertFalse(update(action("Show"), myFixture.editor.contentComponent).presentation.isVisible)
        open("getBooks")
        assertTrue(update(action("Show"), myFixture.editor.contentComponent).presentation.isEnabledAndVisible)
        ToolbeltSettings.getInstance().setEnabled(VerticalMapFeature.id, false)
        assertFalse(update(action("Show"), myFixture.editor.contentComponent).presentation.isVisible)
    }

    fun `test with the caret in nothing the map stays as it is`() {
        show("getBooks(): List<Book>\n")
        val before = panel.map
        open("package app")
        perform(action("Show"), myFixture.editor.contentComponent)
        waitFor("the end of the search") { !panel.cancel.isVisible }
        assertSame(before, panel.map)
    }

    fun `test Start Here goes on from another function, and Back and Forward return`() {
        show("getBooks(): List<Book>\n")
        assertFalse(update(action("Back")).presentation.isEnabled)
        select("function app.OfflineBookRepository.getBooks")
        zoomIn()
        val view = canvas.view

        select("function app.BookViewModel.books")
        perform(action("StartHere"))
        waitFor("the other map") { panel.map!!.start == "app.BookViewModel.books" }
        assertTrue(update(action("Back")).presentation.isEnabled)
        assertFalse(update(action("Forward")).presentation.isEnabled)

        perform(action("Back"))
        waitFor("the first map") { canvas.drawing.map?.start == "app.BookRepository.getBooks" }
        assertEquals("where it was", view, canvas.view)
        assertEquals("with what was selected", "function app.BookViewModel.books", canvas.selected)
        perform(action("Forward"))
        waitFor("the second map") { canvas.drawing.map?.start == "app.BookViewModel.books" }

        perform(action("Back"))
        waitFor("the first map") { canvas.drawing.map?.start == "app.BookRepository.getBooks" }
        select("box app.BookDao")
        perform(action("StartHere"))
        waitFor("a class") { panel.map!!.start == "app.BookDao" }
        assertFalse("a new map ends what was ahead", update(action("Forward")).presentation.isEnabled)
    }

    fun `test from a data class it asks which of the functions that use it is meant`() {
        var offered = emptyList<String>()
        panel.choose = { _, places, _, onChosen -> offered = places.map { it.text }; onChosen(places.first { it.text.startsWith("BookDao") }) }
        start("BookEntity(val title")
        waitFor("the map") { panel.map != null && canvas.drawing.map === panel.map }
        assertEquals(listOf("BookDao.getAll()", "BookDao.insert(BookEntity)"), offered)
        assertEquals("app.BookDao.getAll", panel.map!!.start)

        select("data app.Book")
        panel.choose = { _, places, _, onChosen -> onChosen(places.first { it.text.startsWith("OfflineBookRepository") }) }
        perform(action("StartHere"))
        waitFor("the other map") { panel.map!!.start == "app.OfflineBookRepository.getBooks" }
    }

    fun `test the caret beside a line means what ends there, and in the brackets of a class the class`() {
        file(
            "app/Desk.kt",
            """
            data class Slip(
                val number: Int,
            )
            class SlipDesk(private val dao: BookDao) {
                fun first(): Slip = Slip(dao.getAll().size)

                fun second() {
                    dao.getAll()
                }
            }
            fun count(dao: BookDao) = dao.getAll().size
            """,
        )
        /** What comes of it with the caret right behind [text]: a map, or the question for a data class. */
        fun after(text: String): String {
            var asks: String? = null
            panel.choose = { title, _, _, _ -> asks = title }
            open(text)
            myFixture.editor.caretModel.moveToOffset(myFixture.editor.document.text.indexOf(text) + text.length)
            val before = panel.map
            perform(action("Show"), myFixture.editor.contentComponent)
            waitFor("$text to end") { asks != null || panel.map !== before && !panel.cancel.isVisible }
            return asks ?: panel.map!!.start
        }
        assertEquals("app.SlipDesk.first", after("fun first(): Slip = Slip(dao.getAll().size)"))
        assertEquals("app.SlipDesk.second", after("        dao.getAll()\n    }"))
        assertEquals("between two functions it is the class", "app.SlipDesk", after("dao.getAll().size)\n"))
        assertEquals("app.count", after("= dao.getAll().size"))
        assertEquals("app.SlipDesk", after("class SlipDesk(private val d"))
        // Two functions use it, so that it has to ask.
        edit("app/Desk.kt") { it.replace("fun count(", "fun other(): Slip? = null\nfun count(") }
        assertEquals("Start from what uses Slip", after("data class Slip(\n    val num"))
        assertEquals("Start from what uses Slip", after("data class Slip("))
    }

    fun `test a question about a data class doesn't come up once the map is hidden`() {
        var isAsked = false
        panel.choose = { _, _, _, _ -> isAsked = true }
        panel.isInSight = { false }
        start("BookEntity(val title")
        waitFor("the search") { panel.cancel.isVisible }
        waitFor("its end") { !panel.cancel.isVisible }
        settle()
        assertFalse(isAsked)
    }

    fun `test Back twice at once leaves the map in between as it was`() {
        show("getBooks(): List<Book>\n")
        show("fun add()")
        zoomIn()
        select("function app.BookViewModel.add")
        val view = canvas.view
        show("getAll()")
        canvas.fit()
        select("box app.BookFragment")
        panel.go(-1)
        panel.go(-1)
        waitFor("the first") { canvas.drawing.map?.start == "app.BookRepository.getBooks" }
        perform(action("Forward"))
        waitFor("the one in between") { canvas.drawing.map?.start == "app.BookViewModel.add" }
        assertEquals(view, canvas.view)
        assertEquals("function app.BookViewModel.add", canvas.selected)
    }

    fun `test a theme change right after Back or Forward leaves that map where it was`() {
        show("getBooks(): List<Book>\n")
        zoomIn()
        select("function app.BookViewModel.books")
        val first = canvas.view
        show("fun add()")
        zoomIn()
        zoomIn()
        select("function app.BookViewModel.add")
        val second = canvas.view

        // Before the map is on screen.
        panel.go(-1)
        changeTheme()
        waitFor("the first") { canvas.drawing.map?.start == "app.BookRepository.getBooks" }
        settle()
        assertEquals(first, canvas.view)
        assertEquals("function app.BookViewModel.books", canvas.selected)

        panel.go(1)
        changeTheme()
        waitFor("the second") { canvas.drawing.map?.start == "app.BookViewModel.add" }
        settle()
        assertEquals(second, canvas.view)
        assertEquals("function app.BookViewModel.add", canvas.selected)
    }

    fun `test a box opened right after Back doesn't make the map jump at a later theme change`() {
        file("app/Many.kt", (1..11).joinToString("\n") { "class Other${it}Fragment(private val dao: BookDao) : androidx.fragment.app.Fragment() { fun list$it() { dao.getAll() } }" })
        show("getAll()")
        zoomIn()
        select("function app.BookDao.getAll")
        show("interface BookDao")
        val screens = pointOf(canvas.drawing.items.first { it.text == "12 screens" }.key)

        // Before the map is on screen.
        panel.go(-1)
        press(screens, 1)
        waitFor("the screens of the first") { canvas.drawing.map?.start == "app.BookDao.getAll" && "Other3Fragment" in boxes() }
        settle()
        canvas.zoom(1.7, Point(300, 100))
        select("box app.Other3Fragment")
        val view = canvas.view
        changeTheme()
        settle()
        assertEquals(view, canvas.view)
        assertEquals("box app.Other3Fragment", canvas.selected)
    }

    fun `test Back ends a search`() {
        show("getBooks(): List<Book>\n")
        show("fun add()")
        whileIndexing { finish ->
            start("getAll()")
            waitFor("the search") { panel.cancel.isVisible }
            perform(action("Back"))
            assertFalse(panel.cancel.isVisible)
            finish()
            settle()
        }
        assertEquals("app.BookRepository.getBooks", panel.map!!.start)
        assertTrue("nothing came after it", panel.canGoForward)
    }

    // Opening

    fun `test a click opens the exact line and leaves the focus, and a double click goes there`() {
        show("getBooks(): List<Book>\n")
        click("function app.BookViewModel.books")
        waitFor("the editor") { asked.isNotEmpty() }
        assertEquals("fun books() = repository.getBooks()" to false, asked.single())
        click("function app.BookDao.getAll", clicks = 2)
        waitFor("the focus") { asked.last().second }
        assertEquals("@androidx.room.Query(\"SELECT 1\") fun getAll(): List<BookEntity>" to true, asked.last())
    }

    fun `test it opens the implementation, and Open Interface what callers see`() {
        show("getBooks(): List<Book>\n")
        click("function app.OfflineBookRepository.getBooks")
        waitFor("the editor") { asked.isNotEmpty() }
        assertEquals("override fun getBooks(): List<Book> = dao.getAll().map { it.toBook() }", asked.single().first)
        perform(action("OpenInterface"))
        waitFor("the interface") { asked.size == 2 }
        assertEquals("fun getBooks(): List<Book>" to true, asked.last())
        select("box app.OfflineBookRepository")
        perform(action("OpenInterface"))
        waitFor("the interface itself") { asked.size == 3 }
        assertEquals("interface BookRepository {", asked.last().first)
    }

    fun `test Open Interface has to wait for the end of indexing`() {
        show("getBooks(): List<Book>\n")
        select("function app.OfflineBookRepository.getBooks")
        val place = ActionPlaces.getPopupPlace("map")
        whileIndexing { finish ->
            val shown = update(action("OpenInterface"), place = place).presentation
            assertTrue("it is there, but grey", shown.isVisible && !shown.isEnabled)
            panel.openInterface()
            finish()
            settle()
            assertTrue("nothing opens later, when nobody expects it", asked.isEmpty())
        }
        assertTrue(update(action("OpenInterface"), place = place).presentation.isEnabledAndVisible)
    }

    fun `test a double click on something closed only opens it`() {
        file("app/Many.kt", (1..19).joinToString("\n") { "class Other${it}Fragment(private val dao: BookDao) : androidx.fragment.app.Fragment() { fun list$it() { dao.getAll() } }" })
        show("getAll()")
        val point = pointOf(canvas.drawing.items.first { it.text == "20 screens" }.key)
        press(point, 1)
        waitFor("the screens") { "Other3Fragment" in boxes() }
        assertTrue("something else is there now", canvas.itemAt(point) >= 0)
        press(point, 2)
        settle()
        assertEquals(emptyList<Pair<String, Boolean>>(), asked)
    }

    fun `test a second click before the map has changed opens nothing more`() {
        file("app/Chain.kt", "class Step0(private val dao: BookDao) { fun run0() = dao.getAll() }\n" + (1..90).joinToString("\n") { "class Step$it(private val next: Step${it - 1}) { fun run$it() = next.run${it - 1}() }" } +
            "\nclass StepFragment(private val last: Step90) : androidx.fragment.app.Fragment() { fun show() { last.run90() } }")
        show("getAll()")
        val more = canvas.drawing.items.first { it.kind == ItemKind.MORE }
        val before = boxes().size
        val point = pointOf(more.key)
        press(point, 1)
        press(point, 2)
        waitFor("the next boxes") { boxes().size > before }
        settle()
        assertTrue("${boxes().size - before} came, and one click brings 25 at most", boxes().size - before <= MANY_BOXES)
    }

    fun `test labels, what opens a screen and data classes open what they name`() {
        file(
            "app/Navigation.kt",
            """
            @androidx.compose.runtime.Composable fun BookScreen(viewModel: BookViewModel) { androidx.compose.material3.Text(viewModel.books().toString()) }
            class MainActivity : androidx.activity.ComponentActivity() { fun open(viewModel: BookViewModel) { setContent { BookScreen(viewModel) } } }
            """,
            "import androidx.activity.compose.setContent",
        )
        show("getBooks(): List<Book>\n")
        fun opens(kind: ItemKind, text: String): String {
            val before = asked.size
            click(canvas.drawing.items.first { it.kind == kind && it.text == text }.key)
            waitFor("$text to open") { asked.size > before }
            return asked.last().first
        }
        assertEquals("@dagger.Binds fun bindsBooks(books: OfflineBookRepository): BookRepository", opens(ItemKind.LABEL, "[DataModule]"))
        assertEquals("data class Book(val title: String)", opens(ItemKind.DATA, "Book"))
        assertTrue(opens(ItemKind.OPENED_BY, "opened by MainActivity.open").startsWith("class MainActivity"))
    }

    fun `test functions of the same name ask which one`() {
        file(
            "app/Loans.kt",
            """
            @androidx.room.Dao interface LoanDao {
                @androidx.room.Query("SELECT 1") fun find(id: Int): Int
                @androidx.room.Query("SELECT 2") fun find(title: String): Int
            }
            class LoanFinder(private val dao: LoanDao) { fun search() = dao.find(1) + dao.find("title") }
            """,
        )
        show("search()")
        var offered = emptyList<String>()
        panel.choose = { _, places, _, onChosen -> offered = places.map { it.text }; onChosen(places[1]) }
        click("function app.LoanDao.find")
        waitFor("the editor") { asked.isNotEmpty() }
        assertEquals(listOf("LoanDao.find(Int)", "LoanDao.find(String)"), offered)
        assertEquals("@androidx.room.Query(\"SELECT 2\") fun find(title: String): Int" to false, asked.single())
    }

    fun `test the menu of a function, of a class without an interface, and of nothing`() {
        show("getBooks(): List<Book>\n")
        val menu = action("Popup") as DefaultActionGroup
        fun shown() = menu.getChildren(ActionManager.getInstance()).filterNot { it is Separator }.filter { update(it, place = ActionPlaces.getPopupPlace("map")).presentation.isVisible }.map { it.templatePresentation.text }
        assertEquals(emptyList<String>(), shown())
        select("function app.OfflineBookRepository.getBooks")
        assertEquals(listOf("Open Code", "Open Interface", "Start Here"), shown())
        select("box app.BookViewModel")
        assertEquals(listOf("Open Code", "Start Here"), shown())
        select("data app.Book")
        assertEquals("from a class like this it asks further", listOf("Open Code", "Start Here"), shown())
    }

    fun `test a class with more than one definition has them all in its menu`() {
        file(
            "app/Koin.kt",
            """
            class Clock(private val dao: BookDao) { fun tick() = dao.getAll() }
            val clockModule = module { single { Clock(get()) } }
            @dagger.Module object BridgeModule {
                @dagger.Provides fun providesClock(): Clock = org.koin.java.KoinJavaComponent.get(Clock::class.java)
            }
            """,
            "import org.koin.dsl.module",
        )
        show("tick()")
        select("box app.Clock")
        val group = action("OpenDefinition") as ActionGroup
        val event = update(group, place = ActionPlaces.getPopupPlace("map"))
        assertTrue("${panel.map!!.boxes.first { it.name == "app.Clock" }}", event.presentation.isEnabledAndVisible)
        assertEquals(listOf("app.clockModule", "BridgeModule.providesClock"), group.getChildren(event).map { it.templatePresentation.text })
        perform(group.getChildren(event)[1])
        waitFor("the editor") { asked.isNotEmpty() }
        assertTrue("${asked.single()}", "providesClock" in asked.single().first)
        select("box app.BookDao")
        assertFalse(update(group, place = ActionPlaces.getPopupPlace("map")).presentation.isVisible)
    }

    // Keeping up

    fun `test after an edit it still opens the right line, says it may be out of date, and draws again on a click`() {
        show("getBooks(): List<Book>\n")
        assertFalse(panel.outOfDate.isVisible)
        select("function app.BookViewModel.books")
        zoomIn()
        val view = canvas.view
        edit("app/Ui.kt") { "// One\n// Two\n$it".replace("fun press()", "fun again() { viewModel.books() }\n    fun press()") }
        waitFor("the notice") { panel.outOfDate.isVisible }
        click("function app.BookViewModel.books")
        waitFor("the editor") { asked.isNotEmpty() }
        assertEquals("fun books() = repository.getBooks()", asked.single().first)

        panel.outOfDate.doClick()
        waitFor("the new function") { "again()" in lines() }
        assertFalse(panel.outOfDate.isVisible)
        assertEquals("the zoom stays", view.scale, canvas.view.scale)
        assertEquals("function app.BookViewModel.books", canvas.selected)
        assertFalse("it took the place of the old one", panel.canGoBack)
    }

    fun `test the start is found again however far it has moved`() {
        show("getBooks(): List<Book>\n")
        edit("app/Data.kt") { it.replace("interface BookRepository {", "// Moved\n".repeat(20) + "interface BookRepository {\n    fun other(): Int = 1") }
        waitFor("the notice") { panel.outOfDate.isVisible }
        val before = panel.map
        panel.outOfDate.doClick()
        waitFor("a new map") { panel.map !== before }
        assertEquals("app.BookRepository.getBooks", panel.map!!.start)
    }

    fun `test saving an edit doesn't count as another one, and neither does any other kind of file`() {
        val notes = myFixture.addFileToProject("notes.txt", "one").virtualFile
        edit("app/Ui.kt") { "// One\n$it" }
        show("getBooks(): List<Book>\n")
        FileDocumentManager.getInstance().saveAllDocuments()
        runWriteActionAndWait { notes.setBinaryContent("two".toByteArray()) }
        settle()
        assertFalse(panel.outOfDate.isVisible)
        myFixture.addFileToProject("app/New.kt", "package app")
        waitFor("the new file to count") { panel.outOfDate.isVisible }
    }

    fun `test a file that is deleted under the map`() {
        show("getBooks(): List<Book>\n")
        val before = boxes()
        runWriteActionAndWait { find("app/Ui.kt").delete(this) }
        waitFor("the notice") { panel.outOfDate.isVisible }
        click("function app.BookViewModel.books")
        waitFor("it to say so") { said() == "books() is gone" }
        assertEquals(emptyList<Pair<String, Boolean>>(), asked)
        assertEquals("the map stays", before, boxes())

        select("function app.BookViewModel.books")
        click("function app.BookDao.getAll")
        waitFor("something that is still there") { asked.isNotEmpty() }
        assertEquals("then there is nothing more to say", "", said())
        select("function app.BookViewModel.books")
        perform(action("StartHere"))
        waitFor("it to say so again") { said() == "books is gone" }
        assertEquals(before, boxes())
        asked.clear()

        panel.outOfDate.doClick()
        waitFor("the rest of the map") { boxes() == setOf("BookDao", "OfflineBookRepository") }
        runWriteActionAndWait { find("app/Data.kt").delete(this) }
        waitFor("the notice") { panel.outOfDate.isVisible }
        panel.outOfDate.doClick()
        waitFor("it to say so") { said() == "The code that this map starts from is gone" }
        assertEquals(setOf("BookDao", "OfflineBookRepository"), boxes())
    }

    fun `test bigger letters need bigger boxes`() {
        show("getBooks(): List<Book>\n")
        fun width() = canvas.drawing.boxes.first().bounds.width
        val before = width()
        val font = UIManager.getFont("Label.font")
        try {
            UIManager.put("Label.font", font.deriveFont(font.size2D * 2))
            ApplicationManager.getApplication().messageBus.syncPublisher(LafManagerListener.TOPIC).lookAndFeelChanged(LafManager.getInstance())
            waitFor("the boxes") { width() > before * 1.3 }
        } finally {
            UIManager.put("Label.font", font)
        }
    }

    // What it says

    fun `test it waits for indexing and says so, and a search that is cancelled brings nothing`() = whileIndexing { finish ->
        assertTrue(canvas.emptyText.text, "Right-click a function or a class" in canvas.emptyText.text)
        start("getBooks(): List<Book>\n")
        waitFor("it to say so") { panel.message.text == "Waiting for indexing to finish" }
        panel.cancelSearch()
        assertFalse(panel.cancel.isVisible)
        finish()
        settle()
        assertNull(panel.map)
        assertFalse(update(action("Fit")).presentation.isEnabled)
    }

    fun `test of two searches only the last one counts`() = whileIndexing { finish ->
        start("getBooks(): List<Book>\n")
        waitFor("the first") { panel.cancel.isVisible }
        start("fun add()")
        settle()
        finish()
        waitFor("the second") { panel.map != null }
        settle()
        assertEquals("app.BookViewModel.add", panel.map!!.start)
        assertFalse("the first left nothing", panel.canGoBack)
    }

    fun `test a cancelled search leaves the map that was there`() {
        show("getBooks(): List<Book>\n")
        val before = panel.map
        whileIndexing { finish ->
            start("fun add()")
            waitFor("the search") { panel.cancel.isVisible }
            panel.cancel.doClick()
            finish()
            settle()
        }
        assertSame(before, panel.map)
        assertEquals("", said())
    }

    fun `test Esc cancels a search, and is left to the IDE otherwise`() {
        fun escape() = ActionUtil.getActions(panel).single { action -> action.shortcutSet.shortcuts.any { it in CommonShortcuts.ESCAPE.shortcuts } }
        assertFalse(update(escape()).presentation.isEnabled)
        whileIndexing { finish ->
            start("getBooks(): List<Book>\n")
            waitFor("the search") { panel.cancel.isVisible }
            perform(escape())
            assertFalse(panel.cancel.isVisible)
            finish()
            settle()
        }
        assertNull(panel.map)
        assertFalse(update(escape()).presentation.isEnabled)
    }

    fun `test a search that fails says so, and the next one works`() {
        val real = panel.find
        panel.find = { _, _, _ -> error("made to fail") }
        val logged = LoggedErrorProcessor.executeAndReturnLoggedError {
            start("getBooks(): List<Book>\n")
            waitFor("it to end") { !panel.cancel.isVisible && "failed" in canvas.emptyText.text }
        }
        assertEquals("made to fail", logged.message)
        panel.find = real
        show("getBooks(): List<Book>\n")
        assertEquals("", said())
    }

    fun `test it says when nothing leads to network, storage or a screen`() {
        file("app/Desk.kt", "class Desk { fun open() = greet(); fun greet() {} }")
        show("greet() {}")
        assertEquals("Nothing here leads to network, storage or a screen. This is only what is next to it", said())
        assertEquals(setOf("Desk"), boxes())

        // A screen of its own can't be told that there is none.
        file(
            "app/Many.kt",
            """
            @androidx.compose.runtime.Composable fun AboutScreen() { androidx.compose.material3.Text("About") }
            class AboutActivity : androidx.activity.ComponentActivity() { fun open() { setContent { AboutScreen() } } }
            """,
            "import androidx.activity.compose.setContent",
        )
        show("AboutScreen() {")
        assertEquals("Nothing here leads to network or storage. This is only what is next to it", said())
    }

    fun `test a search that ran out of time goes on when asked`() {
        panel.limit = Duration.ZERO
        show("getBooks(): List<Book>\n")
        assertFalse("BookFragment" in boxes())
        click(canvas.drawing.items.first { it.text == "More uses. Keep looking?" }.key)
        waitFor("the rest") { "BookFragment" in boxes() }
        assertFalse("More uses. Keep looking?" in lines())
    }

    fun `test Copy Vertical Map as Text copies the map that is there`() {
        val copy = action("CopyAsText")
        assertFalse(update(copy).presentation.isEnabled)
        show("getBooks(): List<Book>\n")
        perform(copy)
        assertEquals(panel.map!!.asText(), CopyPasteManager.getInstance().getContents(DataFlavor.stringFlavor))
    }

    // Too much

    fun `test screens fold, and a click or typing opens them`() {
        file("app/Many.kt", (1..9).joinToString("\n") { "class Other${it}Fragment(private val dao: BookDao) : androidx.fragment.app.Fragment() { fun list$it() { dao.getAll() } }" })
        show("getAll()")
        assertTrue("${boxes()}", "10 screens" in lines())
        click(canvas.drawing.items.first { it.text == "10 screens" }.key)
        waitFor("the screens") { "Other3Fragment" in boxes() }
        assertTrue("nothing was opened in an editor", asked.isEmpty())

        edit("app/Many.kt") { "// One\n$it" }
        waitFor("the notice") { panel.outOfDate.isVisible }
        panel.outOfDate.doClick()
        waitFor("a new map") { !panel.outOfDate.isVisible && !panel.cancel.isVisible && canvas.drawing.map === panel.map }
        assertTrue("they stay open when the map is drawn again", "Other3Fragment" in boxes())

        show("getAll()")
        waitFor("a new map") { "10 screens" in lines() }
        SpeedSearchSupply.getSupply(canvas, true)!!.findAndSelectElement("list7")
        waitFor("the one that was typed") { canvas.selected == "function app.Other7Fragment.list7" }
    }

    fun `test a long list opens on a click, and closes again from the menu`() {
        file(
            "app/Many.kt",
            "@androidx.room.Dao interface ShelfDao {\n" + (11..40).joinToString("\n") { "@androidx.room.Query(\"SELECT $it\") fun f$it(): Int" } +
                "\n}\nclass Shelf(private val dao: ShelfDao) { fun all() = " + (11..40).joinToString(" + ") { "dao.f$it()" } + " }",
        )
        show("all()")
        assertFalse("f35()" in lines())
        click(canvas.drawing.items.first { it.text == "20 more functions" }.key)
        waitFor("the rest") { "f35()" in lines() }
        assertTrue(asked.isEmpty())
        select("function app.ShelfDao.f35")
        assertEquals("Show Fewer Functions", closeAgain())
        waitFor("them to go") { "f35()" !in lines() }
        assertEquals("box app.ShelfDao", canvas.selected)
        assertNull(closeAgain())
    }

    fun `test a list that got short offers nothing to close once the map is drawn again`() {
        fun shelf(last: Int) = "@androidx.room.Dao interface ShelfDao {\n" + (11..40).joinToString("\n") { "@androidx.room.Query(\"SELECT $it\") fun f$it(): Int" } +
            "\n}\nclass Shelf(private val dao: ShelfDao) { fun all() = " + (11..last).joinToString(" + ") { "dao.f$it()" } + " }"
        file("app/Many.kt", shelf(40))
        show("all()")
        click(canvas.drawing.items.first { it.text == "20 more functions" }.key)
        waitFor("the rest") { "f35()" in lines() }

        edit("app/Many.kt") { it.substringBefore("@androidx") + shelf(15) }
        waitFor("the notice") { panel.outOfDate.isVisible }
        panel.outOfDate.doClick()
        waitFor("a new map") { !panel.outOfDate.isVisible && !panel.cancel.isVisible && canvas.drawing.map === panel.map && "f35()" !in lines() }
        select("box app.ShelfDao")
        assertNull(closeAgain())
    }

    fun `test screens that were opened fold again from the menu of any of them`() {
        file("app/Many.kt", (1..19).joinToString("\n") { "class Other${it}Fragment(private val dao: BookDao) : androidx.fragment.app.Fragment() { fun list$it() { dao.getAll() } }" })
        show("getAll()")
        click(canvas.drawing.items.first { it.text == "20 screens" }.key)
        waitFor("the screens") { "Other3Fragment" in boxes() }
        select("box app.BookDao")
        assertNull("that has nothing to do with it", closeAgain())
        select("function app.Other3Fragment.list3")
        assertEquals("Close 20 Screens", closeAgain())
        waitFor("them to fold") { "20 screens" in lines() }
        assertEquals("20 screens", canvas.selectedItem()?.text)

        // All twenty would fit in, but nobody could read them.
        canvas.fit()
        SpeedSearchSupply.getSupply(canvas, true)!!.findAndSelectElement("list19")
        waitFor("the one that was typed") { canvas.selected == "function app.Other19Fragment.list19" }
        assertTrue("it can still be read, at ${canvas.view.scale}", canvas.view.scale >= 0.55)
        assertTrue(canvas.view.toScreen(canvas.selectedItem()!!.box).let { it.y >= 0 && it.bottom <= canvas.height })
    }

    // The switch

    fun `test switched off it forgets everything, and works again when switched on`() {
        val factory = VerticalMapToolWindowFactory()
        assertTrue(factory.shouldBeAvailable(project))
        show("getBooks(): List<Book>\n")
        ToolbeltSettings.getInstance().setEnabled(VerticalMapFeature.id, false)
        waitFor("it to go") { panel.map == null }
        assertFalse(factory.shouldBeAvailable(project))
        assertTrue(canvas.drawing.items.isEmpty())
        val counted = KotlinChanges.getInstance(project).count.value
        edit("app/Ui.kt") { "// While it is off\n$it" }
        myFixture.addFileToProject("app/New.kt", "package app")
        assertEquals("it counts nothing", counted, KotlinChanges.getInstance(project).count.value)
        assertFalse(update(action("Fit")).presentation.isEnabled)

        ToolbeltSettings.getInstance().setEnabled(VerticalMapFeature.id, true)
        assertTrue(factory.shouldBeAvailable(project))
        show("getBooks(): List<Book>\n")
        assertEquals(4, boxes().size)
        edit("app/Ui.kt") { "// One\n$it" }
        waitFor("the notice") { panel.outOfDate.isVisible }
        assertFalse(panel.canGoBack)
    }

    fun `test the tool window comes and goes with the switch`() {
        val shown = object : ToolWindowHeadlessManagerImpl.MockToolWindow(project) {
            @Volatile var isThere = true
            override fun isAvailable() = isThere
            override fun setAvailable(value: Boolean) { isThere = value }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            scope.launch { VerticalMapToolWindowFactory().manage(shown, ToolWindowManager.getInstance(project)) }
            // It has to listen first.
            settle()
            ToolbeltSettings.getInstance().setEnabled(VerticalMapFeature.id, false)
            waitFor("it to go") { !shown.isThere }
            ToolbeltSettings.getInstance().setEnabled(VerticalMapFeature.id, true)
            waitFor("it to come back") { shown.isThere }
        } finally {
            scope.cancel()
        }
    }

    // Zooming

    fun `test a pinch zooms the map from where it started`() {
        show("press()")
        // Not in the corner of what the IDE asks, so that the point has to become one of the canvas.
        panel.setSize(1600, 600)
        panel.border = JBUI.Borders.empty(30, 40, 0, 0)
        panel.doLayout()
        val at = middleOf(boxOf("BookFragment"))
        fun under() = canvas.view.run { Point2D.Double(toMapX(at.x.toDouble()), toMapY(at.y.toDouble())) }
        val before = under()
        val viewport = checkNotNull(SwingUtilities.getAncestorOfClass(ZoomableViewport::class.java, canvas)) { "no pinch can reach the map" }
        val zoomable = viewport as ZoomableViewport
        assertNotNull(zoomable.magnificator)
        zoomable.magnificationStarted(SwingUtilities.convertPoint(canvas, at, viewport))
        zoomable.magnify(1.0)
        zoomable.magnificationFinished(1.0)
        assertEquals(2.0, canvas.view.scale, 0.001)
        assertTrue("$before was under the pointer, now ${under()}", under().distance(before) <= 1.0)
    }

    fun `test from a huge map that was fitted in, Actual Size brings back the box it starts at`() {
        file("app/Chain.kt", "class Step0(private val dao: BookDao) { fun run0() = dao.getAll() }\n" + (1..19).joinToString("\n") { "class Step$it(private val next: Step${it - 1}) { fun run$it() = next.run${it - 1}() }" } +
            "\nclass StepFragment(private val last: Step19) : androidx.fragment.app.Fragment() { fun show() { last.run19() } }")
        canvas.size = Dimension(300, 250)
        // Near one end of the map, so fitted in it is near a side of the window.
        show("fun run1()")
        perform(action("Fit"))
        assertTrue("fitted at ${canvas.view.scale}", canvas.view.scale < MapView.SMALLEST)
        assertFalse("further out than the buttons go", isPossible("ZoomOut"))
        assertTrue(isPossible("ZoomIn"))

        perform(action("ActualSize"))
        assertEquals(1.0, canvas.view.scale)
        val start = canvas.view.toScreen(boxOf("Step1").box)
        val heading = canvas.drawing.headingHeight
        assertTrue("$start is in sight, below the headings", start.x >= 0 && start.right <= 300 && start.y >= heading && start.bottom <= 250)
    }

    fun `test the zoom buttons keep the selected box where it is`() {
        show("press()")
        val box = boxOf("BookDao")
        select(box.key)
        val at = middleOf(box)
        for (button in listOf("ZoomIn", "ZoomIn", "ZoomOut", "ActualSize")) {
            perform(action(button))
            assertTrue("$button moved it from $at to ${middleOf(boxOf("BookDao"))}", middleOf(boxOf("BookDao")).distance(at) <= 1.0)
        }
    }

    fun `test with nothing selected in sight the box the map starts at stays where it is`() {
        show("press()")
        val at = middleOf(boxOf("BookFragment"))
        fun check(button: String) {
            perform(action(button))
            assertTrue("$button moved it from $at to ${middleOf(boxOf("BookFragment"))}", middleOf(boxOf("BookFragment")).distance(at) <= 1.0)
        }
        for (button in listOf("ZoomIn", "ZoomIn", "ZoomOut", "ActualSize")) check(button)

        // Something else is selected, but off the side.
        select(boxOf("BookDao").key)
        canvas.size = Dimension((canvas.view.toScreen(boxOf("BookDao").box).x - 5).toInt(), 500)
        canvas.moveTo(canvas.view)
        check("ZoomIn")
    }

    fun `test with the start out of sight too, Zoom In and Zoom Out keep the middle`() {
        show("press()")
        fun middle() = canvas.view.run { Point2D.Double(toMapX(canvas.width / 2.0), toMapY(canvas.height / 2.0)) }
        canvas.zoom(1.7, Point(0, 0))
        canvas.moveTo(canvas.view.movedBy(-canvas.view.toScreen(boxOf("BookFragment").box).right - 10, 0.0))
        assertFalse(canvas.view.toScreen(boxOf("BookFragment").box).right > 0)
        val before = middle()
        for (button in listOf("ZoomIn", "ZoomOut")) {
            perform(action(button))
            assertTrue("$button moved the middle from $before to ${middle()}", middle().distance(before) <= 1.0)
        }
    }

    fun `test with only the edge of the box the map starts at in sight Zoom In keeps the middle`() {
        show("press()")
        fun middle() = canvas.view.run { Point2D.Double(toMapX(canvas.width / 2.0), toMapY(canvas.height / 2.0)) }
        canvas.moveTo(canvas.view.movedBy(5 - canvas.view.toScreen(boxOf("BookFragment").box).right, 0.0))
        val before = middle()
        perform(action("ZoomIn"))
        assertTrue("the middle moved from $before to ${middle()}", middle().distance(before) <= 1.0)
    }

    fun `test a selected box with its middle behind the headings doesn't stay where it is`() {
        show("press()")
        fun middle() = canvas.view.run { Point2D.Double(toMapX(canvas.width / 2.0), toMapY(canvas.height / 2.0)) }
        val box = boxOf("BookDao")
        select(box.key)
        // Its lower part is below them.
        canvas.moveTo(canvas.view.movedBy(0.0, canvas.drawing.headingHeight - 5 - canvas.view.toScreen(box.box).centerY))
        val before = middle()
        perform(action("ZoomIn"))
        assertTrue("the middle moved from $before to ${middle()}", middle().distance(before) <= 1.0)
    }

    fun `test Zoom In never leaves a box only behind the headings, which grow with the zoom`() {
        show("press()")
        canvas.size = Dimension(400, 300)
        canvas.zoom(1 / canvas.view.scale, Point(200, 150))
        val heading = canvas.drawing.headingHeight
        val lowest = canvas.drawing.items.filter { it.kind == ItemKind.BOX }.maxBy { it.box.bottom }
        // Zoomed about the middle, its end would be below the headings as high as they are now, and behind them as high as they get.
        val after = (heading + heading * sqrt(2.0)) / 2
        val box = canvas.view.toScreen(lowest.box)
        canvas.moveTo(canvas.view.movedBy(200 - box.centerX, 150 + (after - 150) / sqrt(2.0) - box.bottom))
        assertEquals("everything else is higher up", 150 + (after - 150) / sqrt(2.0), canvas.view.toScreen(lowest.box).bottom, 0.5)
        val start = canvas.view.toScreen(boxOf("BookFragment").box)
        assertFalse("the start isn't what stays", start.centerX in 0.0..400.0 && start.centerY in heading..300.0)
        perform(action("ZoomIn"))
        val seen = canvas.drawing.items.maxOf { canvas.view.toScreen(it.box).run { if (right <= 0 || x >= 400) 0.0 else minOf(bottom, 300.0) - maxOf(y, heading * canvas.view.scale) } }
        assertTrue("$seen pixels below the headings", seen >= JBUI.scale(4))
    }

    fun `test the zoom buttons are grey with no map and at the limits, and work from the title bar`() {
        for (button in ZOOM_BUTTONS) assertFalse("$button without a map", isPossible(button))
        show("press()")
        assertEquals(1.0, canvas.view.scale)
        assertFalse("already at actual size", isPossible("ActualSize"))
        // The buttons at the top aren't in the panel.
        perform(action("ZoomIn"), myFixture.editor.contentComponent)
        perform(action("ZoomIn"), myFixture.editor.contentComponent)
        assertEquals(2.0, canvas.view.scale, 0.001)
        for ((button, limit) in listOf("ZoomIn" to MapView.LARGEST, "ZoomOut" to MapView.SMALLEST)) {
            var clicks = 0
            while (isPossible(button)) {
                perform(action(button))
                assertTrue("$button never goes grey", ++clicks < 20)
            }
            assertEquals(limit, canvas.view.scale)
        }
        ToolbeltSettings.getInstance().setEnabled(VerticalMapFeature.id, false)
        for (button in ZOOM_BUTTONS) assertFalse("$button switched off", isPossible(button))
    }

    fun `test the keys for zooming work on the map, and are in no keymap`() {
        show("press()")
        val menuKey = if (SystemInfoRt.isMac) InputEvent.META_DOWN_MASK else InputEvent.CTRL_DOWN_MASK
        fun keyed(key: Int, modifiers: Int = menuKey) = ActionUtil.getActions(canvas).firstOrNull { action ->
            action.shortcutSet.shortcuts.any { it is KeyboardShortcut && it.firstKeyStroke == KeyStroke.getKeyStroke(key, modifiers) }
        }
        perform(checkNotNull(keyed(KeyEvent.VK_EQUALS)) { "nothing to zoom in with" })
        assertEquals(sqrt(2.0), canvas.view.scale, 0.001)
        perform(checkNotNull(keyed(KeyEvent.VK_MINUS)) { "nothing to zoom out with" })
        assertEquals(1.0, canvas.view.scale, 0.001)
        assertNull("that is for typing", keyed(KeyEvent.VK_MINUS, 0))
        for (button in ZOOM_BUTTONS) assertEmpty(KeymapManager.getInstance().activeKeymap.getShortcuts("nz.adjmunro.toolbelt.verticalmap.$button"))
    }

    fun `test the title bar has the zoom buttons after Back and Forward, and Fit at the end`() {
        val title = ArrayList<AnAction>()
        val other = object : ToolWindowHeadlessManagerImpl.MockToolWindow(project) {
            override fun setTitleActions(actions: List<AnAction>) {
                title += actions
            }
        }
        VerticalMapToolWindowFactory().createToolWindowContent(project, other)
        try {
            assertEquals(
                listOf("Back to Previous Vertical Map", "Forward to Next Vertical Map", "|", "Zoom Out of Vertical Map", "Zoom In on Vertical Map", "Vertical Map at Actual Size", "Fit Vertical Map"),
                title.map { if (it is Separator) "|" else it.templatePresentation.text },
            )
        } finally {
            other.contentManager.removeAllContents(true)
        }
    }

    // Helpers

    private fun isPossible(button: String) = update(action(button)).presentation.isEnabled

    /** The item for the title of a box, which is all of the box. */
    private fun boxOf(name: String) = canvas.drawing.items.single { it.kind == ItemKind.BOX && it.text == name }

    private fun middleOf(item: PictureItem) = canvas.view.toScreen(item.box).let { Point(it.centerX.roundToInt(), it.centerY.roundToInt()) }

    /** Performs it on what is selected, and says what the menu called it. Null if it wasn't there. */
    private fun closeAgain(): String? {
        val event = update(action("CloseAgain"), place = ActionPlaces.getPopupPlace("map"))
        if (!event.presentation.isEnabledAndVisible) return null
        ActionUtil.performAction(action("CloseAgain"), event)
        return event.presentation.text
    }

    private fun file(path: String, code: String, imports: String = "") {
        myFixture.addFileToProject(path, "package ${path.substringBeforeLast('/').replace('/', '.')}\n$imports\n${code.trimIndent()}\n")
        IndexingTestUtil.waitUntilIndexesAreReady(project)
    }

    private fun find(path: String): VirtualFile = myFixture.findFileInTempDir(path)

    private fun edit(path: String, change: (String) -> String) {
        val document = FileDocumentManager.getInstance().getDocument(find(path))!!
        WriteCommandAction.runWriteCommandAction(project) { document.setText(change(document.text)) }
    }

    /** With the caret at the first [text] in any of the files. */
    private fun open(text: String) {
        val file = listOf("Data", "Ui", "Loans", "Desk", "Many", "Koin", "Chain").mapNotNull { myFixture.tempDirFixture.getFile("app/$it.kt") }.first { text in FileDocumentManager.getInstance().getDocument(it)!!.text }
        myFixture.openFileInEditor(file)
        myFixture.editor.caretModel.moveToOffset(myFixture.editor.document.text.indexOf(text))
    }

    private fun start(text: String) {
        open(text)
        perform(action("Show"), myFixture.editor.contentComponent)
    }

    private fun show(text: String) {
        val before = panel.map
        start(text)
        waitFor("the map") { panel.map !== before && panel.map != null && canvas.drawing.map === panel.map && !panel.cancel.isVisible }
        asked.clear()
    }

    private fun whileIndexing(action: (finish: () -> Unit) -> Unit) {
        val indexing = DumbModeTestUtils.startEternalDumbModeTask(project)
        var isIndexing = true
        val finish = {
            if (isIndexing) DumbModeTestUtils.endEternalDumbModeTaskAndWaitForSmartMode(project, indexing)
            isIndexing = false
        }
        try {
            action(finish)
        } finally {
            finish()
        }
    }

    private fun boxes(): Set<String> = canvas.drawing.boxes.flatMap { it.boxes }.filter { box -> canvas.drawing.folds!!.placeOf(box.name) == box.name }.map { it.name.substringAfterLast('.') }.toSet()

    private fun lines(): List<String> = canvas.drawing.items.map { it.text }

    private fun said(): String = panel.message.text.orEmpty()

    private fun select(key: String) = canvas.select(checkNotNull(canvas.drawing.indexOf(key)) { "no $key in ${canvas.drawing.items.map { it.key }}" })

    private fun zoomIn() = canvas.zoom(1.3, Point(400, 200))

    private fun changeTheme() = ApplicationManager.getApplication().messageBus.syncPublisher(LafManagerListener.TOPIC).lookAndFeelChanged(LafManager.getInstance())

    private fun click(key: String, clicks: Int = 1) = pointOf(key).let { point -> for (count in 1..clicks) press(point, count) }

    private fun pointOf(key: String): Point {
        val item = canvas.drawing.items[checkNotNull(canvas.drawing.indexOf(key)) { "no $key in ${canvas.drawing.items.map { it.key }}" }]
        canvas.scrollTo(canvas.drawing.indexOf(key)!!)
        val box = canvas.view.toScreen(item.box)
        return Point((box.x + 15).roundToInt(), if (item.kind == ItemKind.BOX) (box.y + 10).roundToInt() else box.centerY.roundToInt())
    }

    /** The click with the number [count] of several quick ones. */
    private fun press(point: Point, count: Int) {
        for (id in listOf(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED, MouseEvent.MOUSE_CLICKED)) {
            val modifiers = if (id == MouseEvent.MOUSE_PRESSED) InputEvent.BUTTON1_DOWN_MASK else 0
            canvas.dispatchEvent(MouseEvent(canvas, id, System.currentTimeMillis(), modifiers, point.x, point.y, count, false, MouseEvent.BUTTON1))
        }
    }

    private fun action(name: String): AnAction = ActionManager.getInstance().getAction("nz.adjmunro.toolbelt.verticalmap.$name")

    private fun update(action: AnAction, component: java.awt.Component = canvas, place: String = ActionPlaces.TOOLWINDOW_TITLE): AnActionEvent {
        val kind = if (ActionPlaces.isPopupPlace(place)) ActionUiKind.POPUP else ActionUiKind.TOOLBAR
        val context = DataManager.getInstance().getDataContext(component)
        if (component !== canvas) assertNotNull(CommonDataKeys.EDITOR.getData(context))
        return AnActionEvent.createEvent(action, context, null, place, kind, null).also { ActionUtil.updateAction(action, it) }
    }

    private fun perform(action: AnAction, component: java.awt.Component = canvas) {
        val event = update(action, component)
        assertTrue("${action.templatePresentation.text} is possible", event.presentation.isEnabled)
        ActionUtil.performAction(action, event)
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    }

    private fun waitFor(what: String, condition: () -> Boolean) = PlatformTestUtil.waitWithEventsDispatching({ "Waited for $what, had ${lines()}, said ${said()}" }, condition, 20)

    /** Long enough for something that shouldn't happen. */
    private fun settle() {
        val end = System.nanoTime() + 500.milliseconds.inWholeNanoseconds
        PlatformTestUtil.waitWithEventsDispatching("", { System.nanoTime() > end }, 10)
    }

    private companion object {
        val ZOOM_BUTTONS = listOf("ZoomOut", "ZoomIn", "ActualSize")
    }
}
