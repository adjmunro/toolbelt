package nz.adjmunro.toolbelt.modulemap

import com.intellij.ide.DataManager
import com.intellij.ide.impl.HeadlessDataManager
import com.intellij.ide.ui.LafManager
import com.intellij.ide.ui.LafManagerListener
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.KeyboardShortcut
import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.actionSystem.Toggleable
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileNavigator
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.keymap.KeymapManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.SystemInfoRt
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.replaceService
import com.intellij.ui.ComponentUtil
import com.intellij.ui.PopupHandler
import com.intellij.ui.components.ZoomableViewport
import com.intellij.ui.speedSearch.SpeedSearchSupply
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.forceRespectIsShowingClientProperty
import com.intellij.util.ui.withShowingChanged
import nz.adjmunro.toolbelt.canvas.Bounds
import nz.adjmunro.toolbelt.canvas.MapView
import nz.adjmunro.toolbelt.canvas.Zoom
import nz.adjmunro.toolbelt.core.ToolbeltSettings
import nz.adjmunro.toolbelt.gradlemodel.testing.SyncedModule
import java.awt.Component
import java.awt.DefaultKeyboardFocusManager
import java.awt.KeyboardFocusManager
import java.awt.Point
import java.awt.datatransfer.DataFlavor
import java.awt.event.ActionEvent
import java.awt.event.HierarchyEvent
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import java.awt.event.MouseWheelEvent
import java.awt.geom.Point2D
import java.awt.image.BufferedImage
import javax.accessibility.AccessibleRole
import javax.accessibility.AccessibleState
import javax.swing.KeyStroke
import javax.swing.SwingUtilities
import javax.swing.UIManager
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** The map as someone uses it, kept up to date by the real events. */
class ModuleMapPanelTest : ModuleMapTestCase() {
    private lateinit var panel: ModuleMapPanel

    /** What the IDE was asked to open, and whether to give its editor the focus. Nothing has a window in a test, so the focus itself can't be seen. */
    private val asked = ArrayList<Pair<String, Boolean>>()
    private val canvas get() = panel.canvas

    private val focusManager = object : DefaultKeyboardFocusManager() {
        public override fun setGlobalFocusOwner(component: Component?) = super.setGlobalFocusOwner(component)
    }

    override fun setUp() {
        super.setUp()
        write("settings.gradle.kts")
        include(":app", ":feature:login", ":feature:search", ":core:net", ":core:model", ":core:fakes", ":lone")
        write("app/build.gradle.kts", script(":feature:login", ":feature:search"))
        write("feature/login/build.gradle.kts", script(":core:net"))
        write("feature/search/build.gradle.kts", script(":core:model"))
        write("core/net/build.gradle.kts", script(":core:model", tests = listOf(":core:fakes")))
        write("core/model/build.gradle.kts")
        write("core/fakes/build.gradle.kts")
        write("lone/build.gradle.kts")

        KeyboardFocusManager.setCurrentKeyboardFocusManager(focusManager)
        panel = ModuleMapPanel(project).also { Disposer.register(testRootDisposable, it) }
        val real = FileNavigator.getInstance()
        ApplicationManager.getApplication().replaceService(FileNavigator::class.java, object : FileNavigator by real {
            override fun navigate(descriptor: OpenFileDescriptor, requestFocus: Boolean) {
                asked += descriptor.file.path.removePrefix("$rootPath/") to requestFocus
                real.navigate(descriptor, requestFocus)
            }
        }, testRootDisposable)
        resize(900, 400)
        HeadlessDataManager.fallbackToProductionDataManager(testRootDisposable)
        forceRespectIsShowingClientProperty = true
        ComponentUtil.forceMarkAsShowing(panel, true)
        panel.start()
        waitFor("the first map") { labels().size == 7 }
    }

    override fun tearDown() {
        try {
            showOnScreen(false)
            forceRespectIsShowingClientProperty = false
            KeyboardFocusManager.setCurrentKeyboardFocusManager(null)
            FileEditorManager.getInstance(project).run { openFiles.forEach(::closeFile) }
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    // Clicking

    fun `test a click selects a module and opens its build file, and the map keeps the focus`() {
        click(":core:net")
        assertEquals(":core:net", selected())
        waitFor("the editor") { edited() == "core/net/build.gradle.kts" }
        click(":feature:login")
        waitFor("the other editor") { edited() == "feature/login/build.gradle.kts" }
        assertEquals(listOf("core/net/build.gradle.kts" to false, "feature/login/build.gradle.kts" to false), asked)
    }

    fun `test a double click goes to the editor`() {
        click(":core:net", clicks = 2)
        waitFor("the editor") { edited() == "core/net/build.gradle.kts" }
        assertEquals(listOf("core/net/build.gradle.kts" to false, "core/net/build.gradle.kts" to true), asked)
    }

    fun `test a click beside the modules opens nothing and clears the selection`() {
        click(":core:net")
        waitFor("the editor") { edited() != null }
        mouse(Point(2, 2), MouseEvent.BUTTON1)
        assertNull(selected())
        assertEquals("core/net/build.gradle.kts", edited())
    }

    fun `test a hand that shakes a little still clicks, and a drag doesn't`() {
        val start = middleOf(":core:net")
        drag(start, Point(start.x + 2, start.y + 1))
        assertEquals(":core:net", selected())
        waitFor("the editor") { edited() == "core/net/build.gradle.kts" }

        val other = middleOf(":app")
        drag(other, Point(other.x + 60, other.y - 30))
        assertEquals(":core:net", selected())
        assertEquals("it moved the map", Point(other.x + 60, other.y - 30), middleOf(":app"))
    }

    fun `test a right-click selects without opening`() {
        mouse(middleOf(":feature:login"), MouseEvent.BUTTON3)
        assertEquals(":feature:login", selected())
        assertEquals(emptyList<Pair<String, Boolean>>(), asked)
    }

    fun `test a menu from the keyboard is about the selected module, wherever that is`() {
        select(":core:model")
        zoomIn(times = 12, at = middleOf(":app"))
        assertFalse(isInSight(":core:model"))
        // The IDE's own action asks for the place, and then presses there.
        val point = canvas.bestPopupPosition!!
        mouse(point, MouseEvent.BUTTON3)
        assertEquals(":core:model", selected())
        assertTrue(canvas.contains(point))
    }

    fun `test a menu from the keyboard is about the selected module when only its edge is in sight`() {
        select(":core:model")
        val box = canvas.selectedItem()!!.box
        canvas.moveTo(MapView(1.0, canvas.width - 5 - box.x, 100 - box.y))
        assertTrue(onScreen(":core:model").let { it.x < canvas.width && it.right > canvas.width })
        val point = checkNotNull(canvas.bestPopupPosition) { "nowhere, so the IDE would take the middle" }
        mouse(point, MouseEvent.BUTTON3)
        assertEquals(":core:model", selected())
        assertTrue(canvas.contains(point))
    }

    fun `test a menu from the keyboard leaves a module selected that is too small to press on`() {
        select(":core:model")
        val box = canvas.selectedItem()!!.box
        // Less than a pixel high, and off to one side of where the IDE goes if it gets no place.
        canvas.moveTo(MapView(0.03, 100.9 - box.centerX * 0.03, 100.9 - box.centerY * 0.03))
        val point = checkNotNull(canvas.bestPopupPosition) { "nowhere, so the IDE would take the middle" }
        // A popup needs a real screen. The press is as the IDE's own action makes it: for a menu, and with no button held down.
        canvas.mouseListeners.filterIsInstance<PopupHandler>().forEach(canvas::removeMouseListener)
        canvas.dispatchEvent(MouseEvent(canvas, MouseEvent.MOUSE_PRESSED, 0, 0, point.x, point.y, 1, true, MouseEvent.BUTTON3))
        assertEquals(":core:model", selected())
        // With the mouse it is still about what is there.
        mouse(Point(2, 2), MouseEvent.BUTTON3)
        assertNull(selected())
    }

    // Keys

    fun `test the arrow keys go from box to box, and Enter opens the file`() {
        press(KeyEvent.VK_RIGHT)
        assertEquals("the first one to start with", ":app", selected())
        press(KeyEvent.VK_RIGHT)
        assertTrue(selected() in listOf(":feature:login", ":feature:search"))
        val first = selected()
        press(if (middleOf(":feature:login").y < middleOf(":feature:search").y == (first == ":feature:login")) KeyEvent.VK_DOWN else KeyEvent.VK_UP)
        assertEquals(setOf(":feature:login", ":feature:search"), setOf(first, selected()))
        press(KeyEvent.VK_LEFT)
        assertEquals(":app", selected())
        press(KeyEvent.VK_LEFT)
        assertEquals("there is nothing further left", ":app", selected())
        assertNull("they don't open anything", edited())

        press(KeyEvent.VK_ENTER)
        waitFor("the editor") { edited() == "app/build.gradle.kts" }
        assertEquals(listOf("app/build.gradle.kts" to true), asked)
    }

    fun `test every module can be reached with the arrow keys`() {
        press(KeyEvent.VK_RIGHT)
        val reached = hashSetOf(selected()!!)
        val open = ArrayDeque(reached)
        while (open.isNotEmpty()) {
            val from = open.removeFirst()
            for (key in listOf(KeyEvent.VK_LEFT, KeyEvent.VK_RIGHT, KeyEvent.VK_UP, KeyEvent.VK_DOWN)) {
                canvas.select(labels().indexOf(from))
                press(key)
                if (reached.add(selected()!!)) open += selected()!!
            }
        }
        assertEquals(labels().toSet(), reached)
    }

    fun `test typing jumps to a module and brings it into sight`() {
        zoomIn(times = 20, at = middleOf(":app"))
        assertFalse(isInSight(":core:model"))
        SpeedSearchSupply.getSupply(canvas, true)!!.findAndSelectElement("model")
        assertEquals(":core:model", selected())
        assertTrue(isInSight(":core:model"))
    }

    // Moving around

    fun `test zooming keeps what is under the pointer there`() {
        val at = middleOf(":core:net")
        val before = onMap(at)
        zoomIn(times = 5, at = at)
        assertTrue(canvas.view.scale > 1.3)
        assertEquals(0.0, onMap(at).distance(before), 0.01)
        zoomIn(times = -9, at = at)
        assertTrue(canvas.view.scale < 1)
        assertEquals(0.0, onMap(at).distance(before), 0.01)
    }

    fun `test a pinch zooms from where it started`() {
        // Not in the corner of what the IDE asks, so that the point has to become one of the canvas.
        panel.border = JBUI.Borders.empty(30, 40, 0, 0)
        panel.doLayout()
        val at = middleOf(":app")
        val before = onMap(at)
        pinch(at, 0.3, 1.0)
        assertEquals(2.0, canvas.view.scale, 0.001)
        assertEquals(0.0, onMap(at).distance(before), 0.01)
        pinch(at, -1.0)
        assertEquals("as far out as it was in", 1.0, canvas.view.scale, 0.001)
    }

    // The buttons and keys for zooming

    fun `test two clicks on Zoom In double the zoom, and Actual Size goes back`() {
        assertEquals(1.0, canvas.view.scale)
        assertFalse("already at actual size", isPossible("ActualSize"))
        zoom("ZoomIn")
        zoom("ZoomIn")
        assertEquals(2.0, canvas.view.scale, 0.001)
        zoom("ZoomOut")
        assertEquals(sqrt(2.0), canvas.view.scale, 0.001)
        zoom("ActualSize")
        assertEquals(1.0, canvas.view.scale)
        assertFalse(isPossible("ActualSize"))
    }

    fun `test the zoom buttons keep the selected module where it is`() {
        select(":app")
        val at = middleOf(":app")
        for (button in listOf("ZoomIn", "ZoomIn", "ZoomOut", "ActualSize")) {
            zoom(button)
            assertTrue("$button moved it from $at to ${middleOf(":app")}", middleOf(":app").distance(at) <= 1.0)
        }
    }

    fun `test with nothing selected in sight Zoom In and Zoom Out keep the middle`() {
        fun middle() = canvas.view.run { Point2D.Double(toMapX(canvas.width / 2.0), toMapY(canvas.height / 2.0)) }
        // Selected, but dragged out of sight.
        select(":app")
        canvas.moveTo(canvas.view.movedBy(-onScreen(":app").right - 10, 0.0))
        assertFalse(onScreen(":app").right > 0)
        val before = middle()
        for (button in listOf("ZoomIn", "ZoomOut")) {
            zoom(button)
            assertTrue("$button moved the middle from $before to ${middle()}", middle().distance(before) <= 1.0)
        }
    }

    fun `test with only the edge of the selected module in sight Zoom In keeps the middle`() {
        fun middle() = canvas.view.run { Point2D.Double(toMapX(canvas.width / 2.0), toMapY(canvas.height / 2.0)) }
        select(":app")
        canvas.moveTo(canvas.view.movedBy(5 - onScreen(":app").right, 0.0))
        val before = middle()
        zoom("ZoomIn")
        assertTrue("the middle moved from $before to ${middle()}", middle().distance(before) <= 1.0)
    }

    fun `test Zoom In never leaves less than a few pixels of a module to see`() {
        resize(80, 40)
        canvas.zoom(1 / canvas.view.scale, Point(40, 20))
        // The app at the left edge and the gap after it filling the rest, so that zooming about the middle would leave half a pixel.
        canvas.moveTo(canvas.view.movedBy(40 - 39.5 / sqrt(2.0) - onScreen(":app").right, 20 - onScreen(":app").centerY))
        assertEquals(40 - 39.5 / sqrt(2.0), onScreen(":app").right, 0.5)
        zoom("ZoomIn")
        val seen = labels().maxOf { onScreen(it).run { minOf(minOf(right, 80.0) - maxOf(x, 0.0), minOf(bottom, 40.0) - maxOf(y, 0.0)) } }
        assertTrue("$seen pixels to see", seen >= JBUI.scale(4))
    }

    fun `test zooming about the middle ends fitted, so a new size keeps the zoom`() {
        fun middle() = canvas.view.run { Point2D.Double(toMapX(canvas.width / 2.0), toMapY(canvas.height / 2.0)) }
        perform(action("Fit"))
        val before = middle()
        zoom("ZoomIn")
        assertTrue("about the middle", middle().distance(before) <= 1.0)
        val scale = canvas.view.scale
        resize(700, 300)
        assertEquals(scale, canvas.view.scale)
    }

    fun `test with no width or height there is nothing to zoom, and a fitted map stays fitted`() {
        for ((width, height) in listOf(0 to 400, 900 to 0)) {
            resize(900, 400)
            perform(action("Fit"))
            resize(width, height)
            for (button in ZOOM_BUTTONS) assertFalse("$button at $width by $height", isPossible(button))
            Zoom.entries.forEach(canvas::zoom)
            assertTrue("still fitted at $width by $height", canvas.isFitted)
        }
    }

    fun `test from a huge map that was fitted in, Actual Size shows the module nearest the middle`() {
        resize(400, 300)
        // Long names, so that a box is wider than what is left in sight of a map that is only just on screen.
        chain(61, ":a-module-with-rather-a-long-name-")
        perform(action("Fit"))
        assertTrue("fitted at ${canvas.view.scale}", canvas.view.scale < MapView.SMALLEST / 1.5)
        assertFalse("further out than the buttons go", isPossible("ZoomOut"))
        val fitted = canvas.view.scale
        fun middle() = canvas.view.run { Point2D.Double(toMapX(canvas.width / 2.0), toMapY(canvas.height / 2.0)) }
        val before = middle()
        zoom("ZoomIn")
        assertEquals(fitted * sqrt(2.0), canvas.view.scale, 0.0001)
        assertTrue("boxes of less than a few pixels are still something to see", middle().distance(before) * canvas.view.scale <= 1.0)
        zoom("ZoomOut")
        assertEquals(fitted, canvas.view.scale, 0.0001)

        perform(action("Fit"))
        val nearest = labels().minBy { middleOf(it).distance(200.0, 150.0) }
        zoom("ActualSize")
        assertEquals(1.0, canvas.view.scale)
        assertTrue("$nearest is at ${onScreen(nearest)}", isInSight(nearest))

        // Dragged so far to the side that there is nothing in the middle.
        perform(action("Fit"))
        val first = labels().minBy { onScreen(it).x }
        canvas.moveTo(canvas.view.movedBy(390 - onScreen(first).x, 0.0))
        zoom("ActualSize")
        assertTrue("$first is at ${onScreen(first)}", isInSight(first))
    }

    fun `test Zoom In on the gap between two modules still shows one`() {
        fun isAnythingSeen() = labels().any { onScreen(it).run { right > 0 && x < canvas.width && bottom > 0 && y < canvas.height } }
        resize(100, 60)
        canvas.zoom(1 / canvas.view.scale, Point(50, 30))
        // Halfway from the app to what it needs, which is above and below.
        val gap = (onScreen(":app").right + onScreen(":feature:login").x) / 2
        canvas.moveTo(canvas.view.movedBy(50 - gap, 30 - onScreen(":app").centerY))
        repeat(3) {
            zoom("ZoomIn")
            assertTrue("nothing to see at ${canvas.view.scale}", isAnythingSeen())
        }
    }

    fun `test the zoom buttons stop at the limits, and never leave only the background`() {
        fun isAnythingSeen() = labels().any { onScreen(it).run { right > 0 && x < canvas.width && bottom > 0 && y < canvas.height } }
        for ((button, limit) in listOf("ZoomIn" to MapView.LARGEST, "ZoomOut" to MapView.SMALLEST)) {
            var clicks = 0
            while (isPossible(button)) {
                zoom(button)
                assertTrue("nothing to see after $button at ${canvas.view.scale}", isAnythingSeen())
                assertTrue("$button never goes grey", ++clicks < 20)
            }
            assertEquals(limit, canvas.view.scale)
        }
        assertTrue(isPossible("ZoomIn") && isPossible("ActualSize"))
        canvas.show(MapDrawing.EMPTY)
        for (button in ZOOM_BUTTONS) assertFalse("$button with nothing on the map", isPossible(button))
    }

    fun `test switched off the zoom buttons are grey`() {
        zoom("ZoomIn")
        ToolbeltSettings.getInstance().setEnabled(ModuleMapFeature.id, false)
        for (button in ZOOM_BUTTONS) assertFalse(button, isPossible(button))
        assertFalse(isPossible("Fit"))
    }

    fun `test the keys for zooming work on the map, and are in no keymap`() {
        for ((key, modifiers) in listOf(KeyEvent.VK_PLUS to menuKey, KeyEvent.VK_EQUALS to menuKey, KeyEvent.VK_EQUALS to (menuKey or InputEvent.SHIFT_DOWN_MASK), KeyEvent.VK_ADD to menuKey)) {
            val before = canvas.view.scale
            perform(checkNotNull(keyed(key, modifiers)) { "nothing at ${KeyStroke.getKeyStroke(key, modifiers)}" })
            assertEquals("${KeyStroke.getKeyStroke(key, modifiers)}", before * sqrt(2.0), canvas.view.scale, 0.001)
            perform(checkNotNull(keyed(KeyEvent.VK_MINUS, menuKey)))
            assertEquals(before, canvas.view.scale, 0.001)
        }
        perform(checkNotNull(keyed(KeyEvent.VK_SUBTRACT, menuKey)))
        assertEquals(1 / sqrt(2.0), canvas.view.scale, 0.001)

        for (button in ZOOM_BUTTONS) assertEmpty(KeymapManager.getInstance().activeKeymap.getShortcuts("nz.adjmunro.toolbelt.modulemap.$button"))
        Disposer.dispose(panel)
        assertNull("they go with the panel", keyed(KeyEvent.VK_PLUS, menuKey))
    }

    fun `test plain plus and minus are still for typing to find`() {
        focus()
        for (key in listOf(KeyEvent.VK_PLUS, KeyEvent.VK_EQUALS, KeyEvent.VK_ADD, KeyEvent.VK_MINUS, KeyEvent.VK_SUBTRACT)) {
            assertNull(keyed(key, 0))
            assertNull(keyed(key, InputEvent.SHIFT_DOWN_MASK))
        }
        for (char in listOf('+', '-')) {
            val typed = KeyEvent(canvas, KeyEvent.KEY_TYPED, System.currentTimeMillis(), 0, KeyEvent.VK_UNDEFINED, char)
            // Nothing is showing, so the focus manager wouldn't pass it on by itself, and no box for what is typed can come up.
            focusManager.redispatchEvent(canvas, typed)
            assertTrue("typing to find takes $char", typed.isConsumed)
        }
        assertEquals(1.0, canvas.view.scale)
    }

    fun `test scrolling moves the map, but never out of sight`() {
        val before = middleOf(":core:net")
        wheel(2.0)
        assertTrue(middleOf(":core:net").run { x == before.x && y < before.y })
        wheel(2.0, InputEvent.SHIFT_DOWN_MASK)
        assertTrue(middleOf(":core:net").x < before.x)
        repeat(200) { wheel(5.0) }
        assertTrue("something is left", labels().any(::isInSight))
    }

    fun `test everything fits in at first, after a resize, and when asked`() {
        assertTrue(labels().all(::isInSight))
        resize(300, 150)
        assertTrue(labels().all(::isInSight))

        zoomIn(times = 15, at = middleOf(":app"))
        assertFalse(labels().all(::isInSight))
        val scale = canvas.view.scale
        resize(500, 250)
        assertEquals("the zoom was chosen, so a resize leaves it", scale, canvas.view.scale)
        perform(action("Fit"))
        assertTrue(labels().all(::isInSight))
    }

    // Updates

    fun `test an update keeps the zoom, the place and the selection`() {
        click(":feature:login")
        zoomIn(times = 6, at = middleOf(":feature:login"))
        val (scale, at) = canvas.view.scale to middleOf(":feature:login")
        include(":app", ":a:first", ":a:second", ":feature:login", ":feature:search", ":core:net", ":core:model", ":core:fakes", ":lone")
        write("a/first/build.gradle.kts", script(":app"))
        write("a/second/build.gradle.kts", script(":a:first", ":feature:login"))
        waitFor("the new modules") { ":a:second" in labels() && arrows().contains(":a:second" to ":feature:login") }
        assertEquals(scale, canvas.view.scale)
        assertEquals(":feature:login", selected())
        assertTrue("moved from $at to ${middleOf(":feature:login")}", middleOf(":feature:login").distance(at) <= 1.0)
    }

    fun `test a map that fitted in still does after an update, whatever is selected`() {
        // It goes from the block at the bottom to the far side of the map.
        select(":lone")
        resize(620, 220)
        save("core/model/build.gradle.kts", script(":lone"))
        waitFor("the arrow") { ":core:model" to ":lone" in arrows() }
        assertTrue(labels().all(::isInSight))
        assertEquals(":lone", selected())
    }

    fun `test an edit to a build script counts before it is saved`() {
        assertFalse(":lone" to ":core:model" in arrows())
        val document = FileDocumentManager.getInstance().getDocument(file("lone/build.gradle.kts"))!!
        WriteCommandAction.runWriteCommandAction(project) { document.setText(script(":core:model")) }
        waitFor("the arrow") { ":lone" to ":core:model" in arrows() }
        assertTrue(FileDocumentManager.getInstance().isFileModified(file("lone/build.gradle.kts")))
    }

    fun `test a sync adds what the scripts don't say`() {
        syncWithPlugin()
        waitFor("the arrow") { ":app" to ":lone" in arrows() }
    }

    fun `test the map says so while it leaves out what plugins may add, until the next sync`() {
        syncWithPlugin()
        waitFor("the arrow") { ":app" to ":lone" in arrows() }
        assertFalse(panel.notice.isVisible)
        // Nobody has kept what it said at the sync.
        save("app/build.gradle.kts", script(":feature:login", ":feature:search") + "\n// Later")
        waitFor("the notice") { panel.notice.isVisible }
        assertFalse(":app" to ":lone" in arrows())
        syncWithPlugin()
        waitFor("it to go") { !panel.notice.isVisible }
        assertTrue(":app" to ":lone" in arrows())
    }

    /** A sync that finds a dependency no script has. */
    private fun syncWithPlugin() = sync(
        SyncedModule(":", ""), synced(":app", ":lone"), synced(":feature:login"), synced(":feature:search"), synced(":core:net"),
        synced(":core:model"), synced(":core:fakes"), synced(":lone"),
    )

    fun `test a module that goes away takes the selection with it`() {
        click(":lone")
        waitFor("the editor") { edited() != null }
        include(":app", ":feature:login", ":feature:search", ":core:net", ":core:model", ":core:fakes")
        waitFor("it to go") { ":lone" !in labels() }
        assertNull(selected())
    }

    fun `test nothing is laid out again when nothing on the map changed`() {
        val before = canvas.drawing
        save("lone/build.gradle.kts", "// A comment")
        write("lone/src/main/kotlin/Some.kt")
        settle()
        assertSame(before, canvas.drawing)
    }

    fun `test bigger letters need bigger boxes`() {
        val before = onScreen(":app").width
        val font = UIManager.getFont("Label.font")
        try {
            UIManager.put("Label.font", font.deriveFont(font.size2D * 2))
            ApplicationManager.getApplication().messageBus.syncPublisher(LafManagerListener.TOPIC).lookAndFeelChanged(LafManager.getInstance())
            waitFor("the boxes") { canvas.drawing.modules.first { it.module.label == ":app" }.box.width > before * 1.3 }
        } finally {
            UIManager.put("Label.font", font)
        }
    }

    fun `test it only works while it is on screen`() {
        showOnScreen(false)
        save("lone/build.gradle.kts", script(":core:model"))
        settle()
        assertFalse(":lone" to ":core:model" in arrows())
        showOnScreen(true)
        waitFor("the change it missed") { ":lone" to ":core:model" in arrows() }
    }

    // Options

    fun `test tests are left out until they are switched on, and move nothing`() {
        assertFalse(":core:net" to ":core:fakes" in arrows())
        val before = labels().associateWith(::middleOf)
        perform(action("ShowTestDependencies"))
        waitFor("the arrow") { ":core:net" to ":core:fakes" in arrows() }
        assertEquals(before, labels().associateWith(::middleOf))
        perform(action("ShowTestDependencies"))
        waitFor("it to go") { ":core:net" to ":core:fakes" !in arrows() }
    }

    fun `test Show Only Connected, on another module, and back to where it was`() {
        zoomIn(times = 3, at = middleOf(":app"))
        val view = canvas.view
        val showOnly = action("ShowOnlyConnected")
        assertFalse("nothing is selected", update(showOnly).presentation.isEnabled)

        select(":core:net")
        perform(showOnly)
        waitFor("the others to go") { labels().toSet() == setOf(":app", ":feature:login", ":core:net", ":core:model") }
        assertTrue("fits in", labels().all(::isInSight))
        assertTrue(isOn(showOnly, ActionPlaces.TOOLWINDOW_TITLE))

        select(":core:model")
        assertFalse("the menu is about this one", isOn(showOnly, ActionPlaces.getPopupPlace("map")))
        perform(showOnly, ActionPlaces.getPopupPlace("map"))
        waitFor("all that need it") { labels().toSet() == setOf(":app", ":feature:login", ":feature:search", ":core:net", ":core:model") }

        perform(showOnly, ActionPlaces.TOOLWINDOW_TITLE)
        waitFor("everything") { labels().size == 7 }
        assertEquals(view, canvas.view)
    }

    fun `test the whole map comes back if the module it was about goes`() {
        select(":core:net")
        perform(action("ShowOnlyConnected"))
        waitFor("the others to go") { labels().size == 4 }
        include(":app", ":feature:login", ":feature:search", ":core:model", ":core:fakes", ":lone")
        waitFor("the rest") { labels().size == 6 }
        assertFalse(isOn(action("ShowOnlyConnected"), ActionPlaces.TOOLWINDOW_TITLE))
    }

    fun `test Copy Module Path and the menu`() {
        val menu = action("Popup") as DefaultActionGroup
        val actions = ActionManager.getInstance().let { manager -> menu.getChildren(manager).filterNot { it is Separator } }
        assertEquals(listOf("Open Build File", "Copy Module Path", "Show Only Connected"), actions.map { it.templatePresentation.text })
        val place = ActionPlaces.getPopupPlace("map")
        assertTrue("beside the modules there is no menu", actions.none { update(it, place).presentation.isVisible })

        select(":core:net")
        assertTrue(actions.all { update(it, place).presentation.isEnabledAndVisible })
        perform(actions[1], place)
        assertEquals(":core:net", CopyPasteManager.getInstance().getContents(DataFlavor.stringFlavor))
        perform(actions[0], place)
        waitFor("the editor") { edited() == "core/net/build.gradle.kts" }
        assertEquals(file("core/net/build.gradle.kts"), CommonDataKeys.VIRTUAL_FILE.getData(DataManager.getInstance().getDataContext(canvas)))
    }

    // What it looks like

    fun `test pointing at a module brings out its arrows and neighbours and fades the rest`() {
        val plain = paint()
        fun fillOf(picture: BufferedImage, label: String) = middleOf(label).let { picture.getRGB(it.x, boxTop(label) + 3) }
        move(middleOf(":core:net"))
        val pointed = paint()
        for (label in listOf(":core:net", ":feature:login", ":core:model")) assertEquals(label, fillOf(plain, label), fillOf(pointed, label))
        for (label in listOf(":app", ":lone", ":feature:search")) assertFalse(label, fillOf(plain, label) == fillOf(pointed, label))

        move(Point(2, 2))
        assertEquals("all back", labels().map { fillOf(plain, it) }, labels().map { fillOf(paint(), it) })
        select(":core:net")
        assertEquals("the same if it is selected", fillOf(pointed, ":lone"), fillOf(paint(), ":lone"))
    }

    fun `test a screen reader finds the modules`() {
        val map = canvas.accessibleContext
        assertEquals("Module map", map.accessibleName)
        val entries = (0 until map.accessibleChildrenCount).map { map.getAccessibleChild(it).accessibleContext }
        assertEquals(labels(), entries.map { it.accessibleName })
        val net = entries.first { it.accessibleName == ":core:net" }
        assertEquals("depends on 1, used by 1", net.accessibleDescription)
        assertFalse(net.accessibleStateSet.contains(AccessibleState.SELECTED))
        select(":core:net")
        assertTrue(net.accessibleStateSet.contains(AccessibleState.SELECTED))
        assertSame(net, map.accessibleSelection.getAccessibleSelection(0).accessibleContext)
        assertTrue(net.accessibleComponent.bounds.contains(middleOf(":core:net")))
        assertEquals(AccessibleRole.LIST, map.accessibleRole)

        entries.first { it.accessibleName == ":app" }.accessibleAction.doAccessibleAction(0)
        waitFor("the editor") { edited() == "app/build.gradle.kts" }
    }

    /** The IDE asks what each component at the pointer is inside, and never the component itself. */
    private fun pinch(at: Point, vararg steps: Double) {
        val viewport = checkNotNull(SwingUtilities.getAncestorOfClass(ZoomableViewport::class.java, canvas)) { "no pinch can reach the map" }
        val zoomable = viewport as ZoomableViewport
        assertNotNull(zoomable.magnificator)
        zoomable.magnificationStarted(SwingUtilities.convertPoint(canvas, at, viewport))
        steps.forEach(zoomable::magnify)
        zoomable.magnificationFinished(steps.last())
    }

    private fun isPossible(button: String) = update(action(button)).presentation.isEnabled

    private fun zoom(button: String) {
        assertTrue("$button is possible", isPossible(button))
        perform(action(button))
    }

    /** What the IDE finds on the canvas for a key. */
    private fun keyed(key: Int, modifiers: Int): AnAction? = ActionUtil.getActions(canvas).firstOrNull { action ->
        action.shortcutSet.shortcuts.any { it is KeyboardShortcut && it.firstKeyStroke == KeyStroke.getKeyStroke(key, modifiers) }
    }

    private val menuKey = if (SystemInfoRt.isMac) InputEvent.META_DOWN_MASK else InputEvent.CTRL_DOWN_MASK

    /** [count] modules in a row, each of which needs the next, in place of the others. */
    private fun chain(count: Int, name: String) {
        val names = (1..count).map { "$name$it" }
        names.forEachIndexed { index, name -> write("${name.drop(1)}/build.gradle.kts", names.getOrNull(index + 1)?.let { script(it) }.orEmpty()) }
        include(*names.toTypedArray())
        waitFor("the long map") { labels().size == count && arrows().size == count - 1 }
    }

    private fun include(vararg paths: String) = save("settings.gradle.kts", paths.joinToString("\n") { "include(\"$it\")" })

    private fun labels(): List<String> = canvas.drawing.modules.map { it.module.label }

    private fun arrows(): List<Pair<String, String>> = canvas.drawing.arrows.map { labels()[it.from] to labels()[it.to] }

    private fun selected(): String? = canvas.selectedModule()?.label

    private fun select(label: String) = canvas.select(labels().indexOf(label))

    /** The file in the editor, from the root of the build. */
    private fun edited(): String? = FileEditorManager.getInstance(project).selectedFiles.firstOrNull()?.path?.removePrefix("$rootPath/")

    private fun onScreen(label: String): Bounds = canvas.view.toScreen(canvas.drawing.modules[labels().indexOf(label)].box)

    private fun middleOf(label: String) = onScreen(label).let { Point(it.centerX.roundToInt(), it.centerY.roundToInt()) }

    /** Which place on the map is at [point], from the first module. Whole pixels would be off by more, the further it is zoomed in. */
    private fun onMap(point: Point) = onScreen(labels().first()).let { Point2D.Double((point.x - it.x) / canvas.view.scale, (point.y - it.y) / canvas.view.scale) }

    private fun boxTop(label: String) = onScreen(label).y.toInt()

    private fun isInSight(label: String) = onScreen(label).let { it.x >= 0 && it.y >= 0 && it.right <= canvas.width && it.bottom <= canvas.height }

    private fun resize(width: Int, height: Int) {
        panel.setSize(width, height)
        panel.doLayout()
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    }

    private fun paint(): BufferedImage = BufferedImage(canvas.width, canvas.height, BufferedImage.TYPE_INT_RGB).also {
        val g = it.createGraphics()
        canvas.paint(g)
        g.dispose()
    }

    private fun click(label: String, clicks: Int = 1) = mouse(middleOf(label), MouseEvent.BUTTON1, clicks)

    private fun mouse(point: Point, button: Int, clicks: Int = 1) {
        focus()
        for (count in 1..clicks) for (id in listOf(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED, MouseEvent.MOUSE_CLICKED)) send(id, point, button, count)
    }

    private fun drag(from: Point, to: Point) {
        focus()
        send(MouseEvent.MOUSE_PRESSED, from, MouseEvent.BUTTON1)
        send(MouseEvent.MOUSE_DRAGGED, to, MouseEvent.BUTTON1)
        send(MouseEvent.MOUSE_RELEASED, to, MouseEvent.BUTTON1)
    }

    private fun move(point: Point) = send(MouseEvent.MOUSE_MOVED, point, MouseEvent.NOBUTTON)

    private fun send(id: Int, point: Point, button: Int, count: Int = 1) {
        val modifiers = if (id == MouseEvent.MOUSE_PRESSED || id == MouseEvent.MOUSE_DRAGGED) InputEvent.getMaskForButton(button) else 0
        canvas.dispatchEvent(MouseEvent(canvas, id, System.currentTimeMillis(), modifiers, point.x, point.y, count, false, button))
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    }

    private fun wheel(rotation: Double, modifiers: Int = 0, at: Point = Point(100, 100)) = canvas.dispatchEvent(
        MouseWheelEvent(canvas, MouseEvent.MOUSE_WHEEL, 0, modifiers, at.x, at.y, 0, 0, 0, false, MouseWheelEvent.WHEEL_UNIT_SCROLL, 1, rotation.toInt(), rotation),
    )

    private fun zoomIn(times: Int, at: Point) = repeat(abs(times)) {
        wheel(if (times > 0) -1.0 else 1.0, if (SystemInfoRt.isMac) InputEvent.META_DOWN_MASK else InputEvent.CTRL_DOWN_MASK, at)
    }

    private fun press(key: Int) {
        canvas.getActionForKeyStroke(KeyStroke.getKeyStroke(key, 0)).actionPerformed(ActionEvent(canvas, 0, ""))
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    }

    private fun focus() {
        focusManager.setGlobalFocusOwner(canvas)
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    }

    private fun action(name: String): AnAction = ActionManager.getInstance().getAction("nz.adjmunro.toolbelt.modulemap.$name")

    private fun update(action: AnAction, place: String = ActionPlaces.TOOLWINDOW_TITLE): AnActionEvent {
        val kind = if (ActionPlaces.isPopupPlace(place)) ActionUiKind.POPUP else ActionUiKind.TOOLBAR
        return AnActionEvent.createEvent(action, DataManager.getInstance().getDataContext(canvas), null, place, kind, null)
            .also { ActionUtil.updateAction(action, it) }
    }

    private fun isOn(action: AnAction, place: String) = Toggleable.isSelected(update(action, place).presentation)

    private fun perform(action: AnAction, place: String = ActionPlaces.TOOLWINDOW_TITLE) {
        ActionUtil.performAction(action, update(action, place))
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    }

    private fun showOnScreen(shown: Boolean) {
        ComponentUtil.forceMarkAsShowing(panel, shown)
        withShowingChanged { panel.dispatchEvent(HierarchyEvent(panel, HierarchyEvent.HIERARCHY_CHANGED, panel, null)) }
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    }

    private fun waitFor(what: String, condition: () -> Boolean) =
        PlatformTestUtil.waitWithEventsDispatching({ "Waited for $what, had ${labels()} and ${arrows()}" }, condition, 10)

    /** Long enough for an update that shouldn't come. */
    private fun settle() {
        val end = System.nanoTime() + (panel.updateDelay * 3).inWholeNanoseconds
        PlatformTestUtil.waitWithEventsDispatching("", { System.nanoTime() > end }, 10)
    }

    private companion object {
        val ZOOM_BUTTONS = listOf("ZoomOut", "ZoomIn", "ActualSize")
    }
}
