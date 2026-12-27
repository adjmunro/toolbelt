package nz.adjmunro.toolbelt.verticalmap.picture

import com.intellij.openapi.util.SystemInfoRt
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.ui.speedSearch.SpeedSearchSupply
import com.intellij.util.ui.UIUtil
import nz.adjmunro.toolbelt.canvas.CanvasSpeedSearch
import nz.adjmunro.toolbelt.canvas.LineStyle
import nz.adjmunro.toolbelt.canvas.MapColors
import nz.adjmunro.toolbelt.canvas.MapView
import nz.adjmunro.toolbelt.verticalmap.MapBox
import nz.adjmunro.toolbelt.verticalmap.MapNote
import nz.adjmunro.toolbelt.verticalmap.MapSpot
import nz.adjmunro.toolbelt.verticalmap.Part
import java.awt.Color
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Point
import java.awt.event.ActionEvent
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import java.awt.event.MouseWheelEvent
import java.awt.image.BufferedImage
import javax.accessibility.AccessibleState
import javax.swing.KeyStroke
import kotlin.math.abs
import kotlin.math.roundToInt

/** The map as someone uses it, with a made-up one that has no code behind it. */
class VerticalCanvasTest : BasePlatformTestCase() {
    private val opened = ArrayList<Pair<String, Boolean>>()
    private lateinit var canvas: VerticalCanvas

    private val library = """
        ui HomeScreen
        ui LoanScreen
        vm HomeViewModel : books, refresh
        vm LoanViewModel : loans
        middle BookRepository : getBooks, sync
        middle LoanRepository : getLoans
        net BookApi : fetch
        end LibraryDao : getAll*, getLoans, insert
        HomeScreen > HomeViewModel.books
        HomeScreen > HomeViewModel.refresh
        LoanScreen > LoanViewModel.loans
        HomeViewModel.books > BookRepository.getBooks
        HomeViewModel.refresh > BookRepository.sync
        LoanViewModel.loans > LoanRepository.getLoans
        BookRepository.getBooks > LibraryDao.getAll
        BookRepository.sync > BookApi.fetch
        BookRepository.sync > LibraryDao.insert
        LoanRepository.getLoans > LibraryDao.getLoans
        data BookDto : BookApi.fetch, BookRepository.sync
        data Loan : LoanRepository.getLoans
    """

    private fun draw(text: String = library, size: Dimension = Dimension(1600, 500), change: (MapBox) -> MapBox = { it }) {
        val map = madeUpMap(text, change)
        canvas = VerticalCanvas().apply {
            this.size = size
            show(picture(map, Folds.of(map), AboutCode(), UIUtil.getLabelFont()))
            onOpen = { item, goThere -> opened += item.text to goThere }
            CanvasSpeedSearch.install(this)
        }
    }

    private fun paint(): BufferedImage = BufferedImage(canvas.width, canvas.height, BufferedImage.TYPE_INT_RGB).also {
        val g = it.createGraphics()
        canvas.paint(g)
        g.dispose()
    }

    private fun item(key: String) = canvas.drawing.items[checkNotNull(canvas.drawing.indexOf(key)) { "no $key in ${canvas.drawing.items.map { it.key }}" }]

    /** On the text of an item. The middle of a box is where one of its functions is. */
    private fun at(key: String): Point {
        val item = item(key)
        val box = canvas.view.toScreen(item.box)
        return Point((box.x + 20 * canvas.view.scale).roundToInt(), if (item.kind == ItemKind.BOX) (box.y + 12 * canvas.view.scale).roundToInt() else box.centerY.roundToInt())
    }

    private fun mouse(id: Int, point: Point, button: Int = MouseEvent.NOBUTTON, count: Int = 1) {
        val modifiers = if (id == MouseEvent.MOUSE_PRESSED) InputEvent.getMaskForButton(button) else 0
        canvas.dispatchEvent(MouseEvent(canvas, id, System.currentTimeMillis(), modifiers, point.x, point.y, count, false, button))
    }

    /** As the IDE's own action presses, once it has a place: for a menu, and with no button held down. */
    private fun pressForMenu(point: Point) =
        canvas.dispatchEvent(MouseEvent(canvas, MouseEvent.MOUSE_PRESSED, 0, 0, point.x, point.y, 1, true, MouseEvent.BUTTON3))

    private fun click(key: String, clicks: Int = 1, button: Int = MouseEvent.BUTTON1) = at(key).let { point ->
        for (count in 1..clicks) for (id in listOf(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED, MouseEvent.MOUSE_CLICKED)) mouse(id, point, button, count)
    }

    private fun pointAt(key: String?) = mouse(MouseEvent.MOUSE_MOVED, key?.let(::at) ?: Point(1, 1))

    private fun press(key: Int): String? {
        canvas.getActionForKeyStroke(KeyStroke.getKeyStroke(key, 0)).actionPerformed(ActionEvent(canvas, 0, ""))
        return canvas.selected
    }

    /** The darkest or lightest there is of the text of an item, which is what fading changes. */
    private fun ink(picture: BufferedImage, key: String): Int {
        val item = item(key)
        val box = canvas.view.toScreen(item.box)
        val (from, to) = if (item.kind == ItemKind.BOX) box.y + 7 to box.y + 20 else box.y + 1 to box.bottom - 1
        val back = MapColors.background
        return (box.x.toInt() + 8 until box.right.toInt() - 8).maxOf { x ->
            (from.toInt()..to.toInt()).maxOf { y -> Color(picture.getRGB(x, y)).let { abs(it.red - back.red) + abs(it.green - back.green) + abs(it.blue - back.blue) } }
        }
    }

    private fun isFaded(key: String): Boolean {
        val now = ink(paint(), key)
        val index = canvas.drawing.indexOf(canvas.selected)
        canvas.select(null)
        pointAt(null)
        val full = ink(paint(), key)
        canvas.select(index)
        return now < full * 0.8
    }

    private fun assertStandsOut(what: List<String>, faded: List<String>, by: () -> Unit) {
        for (key in what) { by(); assertFalse("$key stands out", isFaded(key)) }
        for (key in faded) { by(); assertTrue("$key is faded", isFaded(key)) }
    }

    // The path

    fun `test pointing at a function lights up its path from the screen to the table and fades the rest`() {
        draw()
        assertStandsOut(
            listOf("box HomeScreen", "box HomeViewModel", "function HomeViewModel.books", "function BookRepository.getBooks", "function LibraryDao.getAll"),
            listOf("box LoanScreen", "function HomeViewModel.refresh", "function BookRepository.sync", "function LibraryDao.insert", "box BookApi", "data Loan", "data BookDto"),
        ) { pointAt("function BookRepository.getBooks") }
    }

    fun `test the same if it is selected, and a data class goes with whoever uses it`() {
        draw()
        assertStandsOut(
            listOf("function HomeViewModel.refresh", "function BookApi.fetch", "function LibraryDao.insert", "data BookDto"),
            listOf("function HomeViewModel.books", "function LibraryDao.getAll", "box LoanRepository", "data Loan"),
        ) { canvas.select(canvas.drawing.indexOf("function BookRepository.sync")) }
        assertStandsOut(
            listOf("data BookDto", "box BookApi", "function BookRepository.sync"),
            listOf("function BookRepository.getBooks", "box HomeViewModel", "data Loan"),
        ) { pointAt("data BookDto") }
    }

    fun `test a path never turns round`() {
        draw()
        val path = canvas.drawing.paths!!.through(setOf(MapSpot("LibraryDao", "insert")))
        assertEquals(setOf("HomeScreen", "HomeViewModel", "BookRepository", "LibraryDao"), path.spots.map { it.box }.toSet())
        assertFalse("another thing that its caller does", MapSpot("BookApi", "fetch") in path.spots)
    }

    fun `test the title stands for everything in the box`() {
        draw()
        assertStandsOut(listOf("function BookRepository.sync", "function BookRepository.getBooks", "box BookApi", "function HomeViewModel.refresh"), listOf("box LoanScreen", "function LibraryDao.getLoans")) { pointAt("box BookRepository") }
    }

    // Clicking

    fun `test a click opens exactly what it is on, and a double click goes there`() {
        draw()
        click("function BookRepository.sync")
        click("box LibraryDao")
        click("data Loan")
        assertEquals(listOf("sync" to false, "LibraryDao" to false, "Loan" to false), opened)
        opened.clear()
        click("function LibraryDao.insert", clicks = 2)
        assertEquals(listOf("insert" to false, "insert" to true), opened)
        opened.clear()
        click("function LibraryDao.getAll", button = MouseEvent.BUTTON3)
        assertEquals("function LibraryDao.getAll", canvas.selected)
        assertTrue("the right button only selects", opened.isEmpty())
        press(KeyEvent.VK_ENTER)
        assertEquals(listOf("getAll" to true), opened)
    }

    fun `test labels, what opens a screen and notes are lines of their own`() {
        draw("ui* Screen\nend Dao : getAll\nScreen > Dao.getAll") {
            if (it.name == "Dao") it.copy(labels = listOf(link("app.DataModule.providesDao"), link("app.di.httpModule"), link("app.Holder.Companion.dao")), notes = listOf(MapNote.MoreUses, usedThrough("app.Source")))
            else it.copy(openedBy = listOf(link("app.AppNavigation"), link("app.MainActivity.onCreate")))
        }
        val lines = canvas.drawing.items.associate { it.text to it.aim }
        assertTrue("$lines", lines.keys.containsAll(listOf("[DataModule]", "[httpModule]", "[Holder]", "opened by AppNavigation", "opened by MainActivity.onCreate", "More uses. Keep looking?", "Used through Source")))
        assertEquals("app.DataModule.providesDao", (lines.getValue("[DataModule]") as Aim.Code).places.single().name)
        assertEquals("app.AppNavigation", (lines.getValue("opened by AppNavigation") as Aim.Code).places.single().name)
        assertSame(Aim.KeepLooking, lines.getValue("More uses. Keep looking?"))
    }

    fun `test a screen that is opened from many places has one line for them`() {
        draw("ui* Screen") { it.copy(openedBy = (1..14).map { number -> link("app.Opener$number") }) }
        val line = canvas.drawing.items.single { it.kind == ItemKind.OPENED_BY }
        assertEquals("opened from 14 places", line.text)
        assertEquals(14, (line.aim as Aim.Code).places.size)
    }

    fun `test the second click of a double click is ignored if the first has put something else there`() {
        val map = madeUpMap("end* Dao\n" + (1..12).joinToString("\n") { "ui Screen$it : show\nScreen$it.show > Dao" })
        val folds = Folds.of(map)
        fun picture(folds: Folds) = picture(map, folds, AboutCode(), UIUtil.getLabelFont())
        val group = Folds.groupOf(Part.UI)
        canvas = VerticalCanvas().apply {
            size = Dimension(900, 400)
            show(picture(folds))
            onOpen = { item, goThere -> opened += item.text to goThere; if (item.aim is Aim.Open) showOpened(picture(folds.open(group)), group) }
        }
        val point = at(keyOf(group))
        for (count in 1..3) for (id in listOf(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED)) mouse(id, point, MouseEvent.BUTTON1, count)
        assertTrue("something else is there now", canvas.itemAt(point) >= 0)
        assertEquals(listOf("12 screens" to false), opened)
        assertNull("and it isn't selected either", canvas.drawing.indexOf(canvas.selected))
        for (id in listOf(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED)) mouse(id, point, MouseEvent.BUTTON1, 1)
        assertEquals("a click of its own counts", 2, opened.size)
    }

    fun `test a note that leads nowhere does nothing, and doesn't promise to`() {
        draw("ui* Screen\nend Dao\nScreen > Dao") { if (it.name == "Dao") it.copy(notes = listOf(usedThrough("app.Source"))) else it }
        val note = canvas.drawing.items.indexOfFirst { it.kind == ItemKind.NOTE }
        val (forNote, forBox) = listOf(note, canvas.drawing.indexOf("box Dao")!!).map { canvas.accessibleContext.getAccessibleChild(it).accessibleContext.accessibleAction }
        assertEquals(0, forNote.accessibleActionCount)
        assertFalse(forNote.doAccessibleAction(0))
        assertEquals("Open code", forBox.getAccessibleActionDescription(0))
        pointAt(canvas.drawing.items[note].key)
        assertEquals(Cursor.DEFAULT_CURSOR, canvas.cursor.type)
        pointAt("box Dao")
        assertEquals(Cursor.HAND_CURSOR, canvas.cursor.type)
    }

    // Keys

    fun `test a menu from the keyboard is about what is selected`() {
        draw(size = Dimension(700, 300))
        for (scale in listOf(1.0, 2.5)) for (index in canvas.drawing.items.indices) {
            canvas.moveTo(MapView(scale, 0.0, 0.0))
            canvas.select(index)
            // As the IDE's own action does it.
            val point = checkNotNull(canvas.bestPopupPosition) { "nowhere for ${canvas.selected}" }
            assertEquals("$point is on ${canvas.selected}", index, canvas.itemAt(point))
            pressForMenu(point)
            assertEquals(canvas.drawing.items[index].key, canvas.selected)
            assertTrue("$point is in sight", canvas.contains(point))
        }
        canvas.select(null)
        assertNull(canvas.bestPopupPosition)
    }

    fun `test a menu from the keyboard stays on what is selected when that is only just in sight`() {
        draw(size = Dimension(400, 400))
        val row = item("function LibraryDao.insert").box
        val box = item("box LibraryDao").box
        for ((key, view) in listOf(
            // The line is under the heading, the title is above the top, and only an edge is at the side.
            "function LibraryDao.insert" to MapView(1.0, 200 - row.centerX, 5 - row.y),
            "box LibraryDao" to MapView(1.0, 200 - box.centerX, 40 - row.y),
            "box LibraryDao" to MapView(1.0, 395 - box.x, 0.0),
        )) {
            canvas.select(canvas.drawing.indexOf(key))
            canvas.moveTo(view)
            val point = checkNotNull(canvas.bestPopupPosition) { "nowhere for $key at $view, so the IDE would take the middle" }
            assertEquals("$point is on $key", canvas.drawing.indexOf(key), canvas.itemAt(point))
            assertTrue("$point is in sight", canvas.contains(point))
        }
    }

    fun `test a menu from the keyboard keeps what is selected, however far out the map is`() {
        draw(size = Dimension(700, 300))
        // So far out that the lines of a box can cover all of it.
        for (scale in listOf(0.116, 0.2)) for (index in canvas.drawing.items.indices) {
            canvas.moveTo(MapView(scale, 300.0, 100.0))
            val view = canvas.view
            canvas.select(index)
            val point = checkNotNull(canvas.bestPopupPosition) { "nowhere for ${canvas.selected}, so the IDE would take the middle" }
            assertTrue("$point is in sight", canvas.contains(point))
            pressForMenu(point)
            assertEquals("at $scale", canvas.drawing.items[index].key, canvas.selected)
            assertEquals("the map stays where it is", view, canvas.view)
        }
        // With the mouse it is still about what is there.
        canvas.moveTo(MapView(1.0, 0.0, 0.0))
        click("box HomeScreen", button = MouseEvent.BUTTON3)
        assertEquals("box HomeScreen", canvas.selected)
    }

    fun `test the arrow keys follow the path, there and back`() {
        draw()
        assertEquals("the start to begin with", "function LibraryDao.getAll", press(KeyEvent.VK_LEFT))
        assertEquals("function BookRepository.getBooks", press(KeyEvent.VK_LEFT))
        assertEquals("function HomeViewModel.books", press(KeyEvent.VK_LEFT))
        assertEquals("box HomeScreen", press(KeyEvent.VK_LEFT))
        assertEquals("there is nothing further left", "box HomeScreen", press(KeyEvent.VK_LEFT))
        assertEquals("the way it came", "function HomeViewModel.books", press(KeyEvent.VK_RIGHT))
        assertEquals("up and down go from line to line", "function HomeViewModel.refresh", press(KeyEvent.VK_DOWN))
        assertEquals("function BookRepository.sync", press(KeyEvent.VK_RIGHT))
        assertTrue(press(KeyEvent.VK_RIGHT) in listOf("function BookApi.fetch", "function LibraryDao.insert"))
        assertEquals("function BookRepository.sync", press(KeyEvent.VK_LEFT))
        assertTrue("they open nothing", opened.isEmpty())
    }

    fun `test the way back is the one it came, and not the nearest`() {
        draw("ui* One : go\nui Two : go\nui Three : go\nend Dao : get\nOne.go > Dao.get\nTwo.go > Dao.get\nThree.go > Dao.get")
        for (screen in listOf("One", "Two", "Three")) {
            canvas.select(canvas.drawing.indexOf("function $screen.go"))
            assertEquals("function Dao.get", press(KeyEvent.VK_RIGHT))
            assertEquals("function $screen.go", press(KeyEvent.VK_LEFT))
        }
    }

    fun `test the arrow keys skip what is inside a box, as state is on the way to who fills it`() {
        draw("ui* Screen\nvm Model : load, state\nend Dao : get\nScreen > Model.state\nModel.state > Model.load\nModel.load > Dao.get")
        canvas.select(canvas.drawing.indexOf("function Model.state"))
        assertEquals("function Dao.get", press(KeyEvent.VK_RIGHT))
    }

    fun `test everything can be reached with the arrow keys`() {
        draw()
        press(KeyEvent.VK_RIGHT)
        val reached = hashSetOf(canvas.selected!!)
        val open = ArrayDeque(reached)
        while (open.isNotEmpty()) {
            val from = open.removeFirst()
            for (key in listOf(KeyEvent.VK_LEFT, KeyEvent.VK_RIGHT, KeyEvent.VK_UP, KeyEvent.VK_DOWN)) {
                canvas.select(canvas.drawing.indexOf(from))
                if (reached.add(press(key)!!)) open += canvas.selected!!
            }
        }
        assertEquals(canvas.drawing.items.map { it.key }.toSet(), reached)
    }

    fun `test typing finds functions, boxes and data classes, and asks for what is behind a closed box`() {
        draw()
        val search = SpeedSearchSupply.getSupply(canvas, true)!!
        search.findAndSelectElement("insert")
        assertEquals("function LibraryDao.insert", canvas.selected)
        search.findAndSelectElement("BookDto")
        assertEquals("data BookDto", canvas.selected)

        draw { if (it.name == "BookRepository") it.copy(interfaces = listOf("app.Shelves")) else it }
        SpeedSearchSupply.getSupply(canvas, true)!!.findAndSelectElement("Shelves")
        assertEquals("an interface isn't always named like its implementation", "interface BookRepository", canvas.selected)

        val asked = ArrayList<MapSpot>()
        draw((1..9).joinToString("\n") { "ui Screen$it : show$it\nScreen$it.show$it > Dao" } + "\nend* Dao : ${(10..30).joinToString { "get$it" }}")
        canvas.onReveal = asked::add
        val other = SpeedSearchSupply.getSupply(canvas, true)!!
        other.findAndSelectElement("show7")
        other.findAndSelectElement("get29")
        assertEquals(listOf(MapSpot("Screen7", "show7"), MapSpot("Dao", "get29")), asked)
    }

    // What it looks like

    fun `test a worker has a dashed arrow, and a call a plain one`() {
        draw("ui* Screen\nui Worker\nmiddle Repository\nScreen > Repository\nRepository ~> Worker")
        val numbers = canvas.drawing.boxes.map { it.name }
        assertEquals(
            mapOf("Screen to Repository" to LineStyle.PLAIN, "Repository to Worker" to LineStyle.DASHED),
            canvas.drawing.arrows.associate { "${numbers[it.from]} to ${numbers[it.to]}" to it.style },
        )
    }

    fun `test long names are shortened and keep their end, with the full name in the tooltip`() {
        draw("ui* Screen\nmiddle CompositeUserNewsResourceRepositoryOfTheLendingLibraryRepository : f\nScreen > CompositeUserNewsResourceRepositoryOfTheLendingLibraryRepository.f")
        val item = item("box CompositeUserNewsResourceRepositoryOfTheLendingLibraryRepository")
        assertTrue(item.label, item.label.startsWith("CompositeUser") && item.label.endsWith("Repository") && "…" in item.label)
        val metrics = canvas.getFontMetrics(canvas.drawing.fonts.title)
        assertTrue("it fits in its box", metrics.stringWidth(item.label) < item.box.width)
        val tip = canvas.getToolTipText(MouseEvent(canvas, MouseEvent.MOUSE_MOVED, 0, 0, at(item.key).x, at(item.key).y, 0, false))
        assertTrue(tip!!.contains("CompositeUserNewsResourceRepositoryOfTheLendingLibraryRepository"))
    }

    fun `test nothing in a box sticks out of it`() {
        draw()
        for (box in canvas.drawing.boxes) for (line in box.lines) {
            val item = canvas.drawing.items[line]
            assertTrue(item.key, item.box.x >= box.bounds.x && item.box.right <= box.bounds.right && item.box.y >= box.bounds.y && item.box.bottom <= box.bounds.bottom)
        }
        val strip = canvas.drawing.items.filter { it.kind == ItemKind.DATA }
        assertTrue("the strip is below everything", strip.all { item -> item.box.y > canvas.drawing.lanes.maxOf { it.bounds.bottom } })
        assertTrue("its first class doesn't touch the heading", strip.first().box.x - canvas.drawing.dataHeading!!.first > 2 * LANE_INSET)
    }

    fun `test a screen reader finds boxes and lines, and says where they are`() {
        draw()
        val map = canvas.accessibleContext
        assertEquals("Vertical map", map.accessibleName)
        val entries = (0 until map.accessibleChildrenCount).map { map.getAccessibleChild(it).accessibleContext }
        fun entry(name: String) = entries.first { it.accessibleName == name }
        assertEquals("Network and storage, the start, uses 0, used by 2", entry("LibraryDao").accessibleDescription)
        assertEquals("ViewModel, uses 1, used by 1", entry("HomeViewModel").accessibleDescription)
        assertEquals("in BookRepository", entry("sync").accessibleDescription)
        assertEquals("data class", entry("Loan").accessibleDescription)
        entry("sync").accessibleAction.doAccessibleAction(0)
        assertEquals(listOf("sync" to true), opened)
        assertTrue(entry("sync").accessibleStateSet.contains(AccessibleState.SELECTED))
    }

    // How it comes up, and how fast

    fun `test a map with room for it is fitted in, and one that would be too small to read comes up at its start`() {
        draw()
        canvas.showFirst()
        assertTrue(canvas.isFitted)

        draw(size = Dimension(420, 260))
        canvas.showFirst()
        assertFalse(canvas.isFitted)
        assertTrue("readable at ${canvas.view.scale}", canvas.view.scale >= 0.55)
        val start = canvas.view.toScreen(item("function LibraryDao.getAll").box)
        assertTrue("$start is in sight", start.x >= 0 && start.right <= 420 && start.y >= 0 && start.bottom <= 260)
        canvas.fit()
        assertTrue(canvas.drawing.items.map { canvas.view.toScreen(it.box) }.all { it.x >= 0 && it.right <= 420 && it.y >= 0 && it.bottom <= 260 })
    }

    fun `test what a click opens is where the click was`() {
        val map = madeUpMap("end* Dao\n" + (1..40).joinToString("\n") { "ui Screen$it : show\nScreen$it.show > Dao" } + "\nmiddle Hub\nHub > Dao")
        val folds = Folds.of(map)
        fun picture(folds: Folds) = picture(map, folds, AboutCode(), UIUtil.getLabelFont())
        for (isFitted in listOf(true, false)) {
            canvas = VerticalCanvas().apply { size = Dimension(900, 300); show(picture(folds)) }
            if (!isFitted) canvas.zoom(1.5, Point(100, 100))
            val group = Folds.groupOf(Part.UI)
            val before = canvas.view.toScreen(item(keyOf(group)).box)
            val scale = canvas.view.scale
            canvas.showOpened(picture(folds.open(group)), group)
            assertEquals("not shrunk until nobody can read it", scale, canvas.view.scale)
            val screens = canvas.drawing.boxes.filter { it.part == Part.UI }.map { canvas.view.toScreen(it.bounds) }
            assertEquals(40, screens.size)
            assertTrue("one of them is at $before", screens.any { abs(it.x - before.x) < 1 && abs(it.y - before.y) < 1 })
        }
    }

    fun `test the headings stay in sight`() {
        draw(size = Dimension(900, 200))
        val lane = canvas.drawing.lanes.last().bounds
        fun strip(y: Double): List<Int> {
            canvas.moveTo(MapView(1.0, -lane.x + 20, y))
            val picture = paint()
            return (0 until 29).flatMap { row -> (22 until lane.width.toInt()).map { picture.getRGB(it, row) } }
        }
        val written = strip(-60.0)
        assertTrue("it has letters in it", written.distinct().size > 3)
        assertEquals("the same wherever the map is", written, strip(-90.0))
        val atHome = strip(0.0)
        assertEquals("and the same as at the top of the map, below its round corners", atHome.drop(8 * (lane.width.toInt() - 22)), written.drop(8 * (lane.width.toInt() - 22)))
    }

    fun `test a heading that stays at the top hides what is under it, for clicks and for the arrow keys too`() {
        draw(size = Dimension(1600, 200))
        val row = item("function LibraryDao.insert")
        canvas.moveTo(MapView(1.0, 0.0, -row.box.y + 5))
        val point = Point(row.box.centerX.toInt(), 5 + row.box.height.toInt() / 2)
        assertEquals("under the heading", -1, canvas.itemAt(point))
        mouse(MouseEvent.MOUSE_PRESSED, point, MouseEvent.BUTTON1)
        mouse(MouseEvent.MOUSE_RELEASED, point, MouseEvent.BUTTON1)
        assertTrue(opened.isEmpty())
        canvas.select(canvas.drawing.indexOf(row.key), isScrolling = true)
        assertTrue("it comes out from under it", canvas.view.toScreen(row.box).y >= canvas.drawing.headingHeight)
        val now = canvas.view.toScreen(row.box)
        assertEquals(canvas.drawing.indexOf(row.key), canvas.itemAt(Point(now.centerX.toInt(), now.centerY.toInt())))
    }

    // Lines and outlines, to the pixel

    private fun colorAt(picture: BufferedImage, x: Double, y: Double) = Color(picture.getRGB((canvas.view.x + x * canvas.view.scale).toInt(), (canvas.view.y + y * canvas.view.scale).toInt()))

    private fun isNear(a: Color, b: Color) = abs(a.red - b.red) + abs(a.green - b.green) + abs(a.blue - b.blue) < 60

    fun `test the start has an outline, and nothing else does`() {
        draw("ui Screen\nvm* Model\nScreen > Model")
        canvas.moveTo(MapView(1.0, 20.0, 0.0))
        val picture = paint()
        val (screen, model) = listOf("Screen", "Model").map { name -> canvas.drawing.boxes.first { it.name == name }.bounds }
        assertTrue(isNear(MapColors.text, colorAt(picture, model.centerX, model.y - 3)))
        assertFalse(isNear(MapColors.text, colorAt(picture, screen.centerX, screen.y - 3)))
    }

    fun `test an arrow that ends at the start isn't covered by its outline`() {
        draw("ui Screen\nvm* Model\nScreen > Model")
        canvas.moveTo(MapView(1.0, 20.0, 0.0))
        val end = canvas.drawing.arrows.single().route.last()
        assertTrue(isNear(MapColors.arrow, colorAt(paint(), end.x2 - 3, end.y2)))
        canvas.select(canvas.drawing.indexOf("box Screen"))
        assertTrue("nor if it is lit", isNear(MapColors.accent, colorAt(paint(), end.x2 - 3, end.y2)))
    }

    fun `test the head of an arrow points where the arrow goes`() {
        draw("ui* One\nui Two\nvm Model\nOne > Two\nOne > Model")
        canvas.moveTo(MapView(1.0, 40.0, 0.0))
        val picture = paint()
        val (down, right) = canvas.drawing.arrows.map { it.route.last() }.partition { it.x1 == it.x2 }.let { (down, right) -> down.single() to right.single() }
        fun isDrawn(x: Double, y: Double) = isNear(MapColors.arrow, colorAt(picture, x, y))
        // Wide behind the point, and as thin as a line beside it.
        val back = if (down.y2 > down.y1) -5 else 5
        assertTrue(isDrawn(down.x2 - 2, down.y2 + back) && isDrawn(down.x2 + 1, down.y2 + back))
        assertTrue(isDrawn(right.x2 - 6, right.y2 - 2) && isDrawn(right.x2 - 6, right.y2 + 1))
        assertFalse(isDrawn(down.x2 - 5, down.y2 + back / 5) || isDrawn(right.x2 - 1, right.y2 - 4))
    }

    fun `test what is selected has a border`() {
        draw()
        canvas.moveTo(MapView(1.0, 20.0, 0.0))
        for ((key, inset) in listOf("box BookRepository" to 0, "function BookRepository.sync" to 2, "data Loan" to 0)) {
            val box = item(key).box
            fun edge() = colorAt(paint(), box.centerX, box.y)
            canvas.select(null)
            assertFalse(key, isNear(MapColors.accent, edge()))
            canvas.select(canvas.drawing.indexOf(key))
            assertTrue("$key, ${edge()}", isNear(MapColors.accent, edge()))
        }
    }

    fun `test a map that was fitted in doesn't shrink out of reach`() {
        draw(size = Dimension(350, 200))
        val before = MapView(1.0, 0.0, 0.0)
        canvas.fit()
        assertTrue(canvas.view.scale < 0.55)
        canvas.keepReadable(before)
        assertEquals(1.0, canvas.view.scale)
        draw()
        canvas.fit()
        val fitted = canvas.view
        canvas.keepReadable(before)
        assertEquals("one that can be read stays as it is", fitted, canvas.view)
    }

    fun `test sixty boxes with three hundred functions stay smooth`() {
        val map = bigMap(60, 300)
        val everything = map.boxes.flatMap { box -> box.functions.map { MapSpot(box.name, it.name) } }.fold(Folds.of(map)) { folds, spot -> folds.openTo(spot) }
        canvas = VerticalCanvas().apply {
            size = Dimension(1600, 900)
            show(picture(map, everything, AboutCode(), UIUtil.getLabelFont()))
        }
        assertEquals(60, canvas.drawing.boxes.size)
        assertEquals(300, canvas.drawing.items.count { it.kind == ItemKind.FUNCTION })
        repeat(20) { paint() }
        val rows = canvas.drawing.items.filter { it.kind == ItemKind.FUNCTION }.map { it.key }
        val start = System.nanoTime()
        repeat(30) { round ->
            // Moving, zooming and pointing, each of which paints everything.
            val zoom = if (SystemInfoRt.isMac) InputEvent.META_DOWN_MASK else InputEvent.CTRL_DOWN_MASK
            canvas.dispatchEvent(MouseWheelEvent(canvas, MouseEvent.MOUSE_WHEEL, 0, if (round % 2 == 0) zoom else 0, 700, 400, 0, 0, 0, false, MouseWheelEvent.WHEEL_UNIT_SCROLL, 1, 1, if (round % 4 < 2) 0.5 else -0.5))
            pointAt(rows[round * 7 % rows.size])
            paint()
        }
        val millis = (System.nanoTime() - start) / 30 / 1_000_000
        assertTrue("$millis ms for a frame", millis < 60)
    }
}
