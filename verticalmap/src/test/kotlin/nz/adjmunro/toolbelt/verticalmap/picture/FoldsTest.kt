package nz.adjmunro.toolbelt.verticalmap.picture

import junit.framework.TestCase
import nz.adjmunro.toolbelt.verticalmap.MANY_BOXES
import nz.adjmunro.toolbelt.verticalmap.MapSpot
import nz.adjmunro.toolbelt.verticalmap.Part
import nz.adjmunro.toolbelt.verticalmap.VerticalMap

/** What closes when there is too much on a map, and what a click brings back. */
class FoldsTest : TestCase() {
    private fun Folds.shown(map: VerticalMap) = map.boxes.map { it.name }.filter { placeOf(it) == it }

    /** A chain of [length] boxes that [from] leads to. */
    private fun chain(from: String, name: String, length: Int) =
        (1..length).joinToString("\n") { "middle $name$it" } + "\n" + (1..length).joinToString("\n") { "${if (it == 1) from else "$name${it - 1}"} > $name$it" }

    private fun screens(count: Int, part: String = "ui") = madeUpMap(
        "end* Dao\n" + (1..count).joinToString("\n") { "$part Screen$it\nScreen$it > Dao" },
    )

    fun `test a map of ordinary size shows everything`() {
        val map = madeUpMap("ui* Screen\n" + chain("Screen", "Step", 24))
        assertEquals(25, Folds.of(map).shown(map).size)
    }

    fun `test more than eight screens fold into one, whatever else there is, and a click opens them`() {
        assertTrue(Folds.of(screens(8)).folded.isEmpty())
        val map = screens(9)
        val folds = Folds.of(map)
        assertEquals(9, folds.folded.getValue(Part.UI).size)
        assertEquals(listOf("Dao"), folds.shown(map))
        assertEquals(Folds.groupOf(Part.UI), folds.placeOf("Screen3"))
        assertEquals(10, folds.open(Folds.groupOf(Part.UI)).shown(map).size)
        assertEquals("ViewModels too", 9, Folds.of(screens(9, "vm")).folded.getValue(Part.VIEW_MODEL).size)
    }

    fun `test the screen that the map starts from stays out of the fold`() {
        val map = madeUpMap((1..12).joinToString("\n") { "ui${if (it == 5) "*" else ""} Screen$it\nScreen$it > Dao" } + "\nend Dao")
        assertEquals(setOf("Screen5", "Dao"), Folds.of(map).shown(map).toSet())
    }

    private val repositories = """
        ui HomeScreen
        vm* HomeViewModel
        middle ~GetHome
        middle ~HomeRepository
        middle HomeSource
        middle ~UserRepository
        end HomeDao
        HomeScreen > HomeViewModel
        HomeViewModel > GetHome
        GetHome > HomeRepository
        HomeRepository > HomeSource
        HomeRepository > HomeDao
        HomeRepository > UserRepository
        HomeSource > HomeDao
    """.trimIndent()

    fun `test with too many boxes a repository closes that only another repository asks`() {
        val map = madeUpMap(repositories + "\n" + chain("UserRepository", "User", 20))
        val folds = Folds.of(map)
        assertEquals(mapOf("UserRepository" to 20), folds.behind)
        assertEquals("a use case asks for the first repository, so that one stays open", 7, folds.shown(map).size)
        assertEquals(27, folds.open("UserRepository").shown(map).size)
        assertTrue(folds.open("UserRepository").behind.isEmpty())
    }

    fun `test it stays open if there is room, if ViewModels never ask for it, or if it is on the map for another reason`() {
        fun closed(text: String) = Folds.of(madeUpMap(text)).behind.keys
        assertEquals(emptySet<String>(), closed(repositories + "\n" + chain("UserRepository", "User", 18)))
        // Then only the distance counts, and the end of the long chain closes.
        fun isClosed(text: String) = "UserRepository" in closed(text + "\n" + chain("UserRepository", "User", 20))
        assertTrue(isClosed(repositories))
        assertFalse("a source has no map of its own", isClosed(repositories.replace("~UserRepository", "UserRepository")))
        assertFalse("the ViewModel asks for it too", isClosed("$repositories\nHomeViewModel > UserRepository"))
        assertFalse("the map starts from it", isClosed(repositories.replace("vm*", "vm").replace("middle ~User", "middle* ~User")))
    }

    fun `test a wrapper around a repository does not close it`() {
        val text = repositories + "\n" + chain("UserRepository", "User", 20)
        val map = madeUpMap(text) { if (it.name in setOf("HomeRepository", "UserRepository")) it.copy(interfaces = listOf("Repository")) else it }
        assertFalse("UserRepository" in Folds.of(map).behind)
    }

    fun `test what else leads to a box keeps it in sight`() {
        val map = madeUpMap(repositories + "\n" + chain("UserRepository", "User", 20) + "\nHomeSource > User20")
        val folds = Folds.of(map)
        assertTrue("User20" in folds.shown(map))
    }

    fun `test then the boxes furthest from the start close`() {
        val map = madeUpMap("ui* Screen\n" + chain("Screen", "Left", 20) + "\n" + chain("Screen", "Right", 20))
        val folds = Folds.of(map)
        assertEquals(MANY_BOXES, folds.shown(map).size)
        assertEquals(setOf("Left12", "Right12"), folds.behind.keys)
        assertEquals(listOf(8, 8), folds.behind.values.toList())
        val opened = folds.open("Left12")
        assertTrue("Left20" in opened.shown(map))
        assertEquals("the other one stays closed", setOf("Right12"), opened.behind.keys)
    }

    fun `test a class with too many neighbours still shows some, and those that lead further first`() {
        val map = madeUpMap("middle* Hub\n" + (1..60).joinToString("\n") { "middle Part$it\nHub > Part$it" } + "\nend Dao\nPart60 > Dao\nPart59 > Dao")
        val folds = Folds.of(map)
        assertEquals(MANY_BOXES, folds.shown(map).size)
        assertTrue(folds.shown(map).containsAll(listOf("Hub", "Part59", "Part60")))
        assertEquals("the rest of the sixty", 60 - 24, folds.behind["Hub"])
    }

    fun `test opening a box with a great many behind it brings the nearest`() {
        val map = madeUpMap("ui* Screen\nmiddle Hub\nScreen > Hub\n" + (1..5).joinToString("\n") { chain("Hub", "Chain$it-", 30) })
        val folds = Folds.of(map)
        val opened = folds.behind.keys.fold(folds) { all, name -> all.open(name) }
        assertTrue("some came", opened.shown(map).size > folds.shown(map).size)
        assertTrue("and some are still behind", opened.behind.isNotEmpty())
    }

    fun `test whatever is searched for comes into sight, wherever it is`() {
        val map = madeUpMap("ui* Screen\n" + (1..5).joinToString("\n") { chain("Screen", "Chain$it-", 30) } + "\n" + (1..9).joinToString("\n") { "vm Model$it\nScreen > Model$it" })
        val folds = Folds.of(map)
        for (box in map.boxes) assertTrue(box.name, box.name in folds.openTo(MapSpot(box.name, null)).shown(map))
    }

    fun `test what no arrow leads to is there from the start`() {
        val map = madeUpMap("ui* Screen\n" + chain("Screen", "Step", 40) + "\nmiddle Alone")
        assertTrue("Alone" in Folds.of(map).shown(map))
    }

    fun `test a box with a great many functions lists the first, and the one the map starts from`() {
        val names = (10..40).map { "f$it" }
        val map = madeUpMap("end Dao : ${names.joinToString { if (it == "f35") "$it*" else it }}")
        val folds = Folds.of(map)
        val listed = folds.listed(map.boxes.single()).map { it.name }
        assertEquals(names.take(9) + "f35", listed)
        assertEquals(names, folds.listAll("Dao").listed(map.boxes.single()).map { it.name })
        assertTrue("f38" in folds.openTo(MapSpot("Dao", "f38")).listed(map.boxes.single()).map { it.name })
        val short = madeUpMap("end* Dao : ${names.take(12).joinToString()}")
        assertEquals("twelve still fit", 12, Folds.of(short).listed(short.boxes.single()).size)
    }

    fun `test drawing the map again keeps what was opened`() {
        val text = "ui* Screen\n" + chain("Screen", "Left", 20) + "\n" + chain("Screen", "Right", 20)
        val before = Folds.of(madeUpMap(text)).open("Left12")
        val map = madeUpMap("$text\nend Dao\nLeft20 > Dao")
        val after = Folds.of(map).openedLike(before)
        assertTrue("Left20" in after.shown(map))
        assertFalse("Right20" in after.shown(map))
    }
}
