package nz.adjmunro.toolbelt.gradlefiles

import com.intellij.ide.DataManager
import com.intellij.ide.impl.HeadlessDataManager
import com.intellij.ide.projectView.impl.ProjectViewState
import com.intellij.ide.ui.UISettings
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.actionSystem.impl.Utils
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vcs.FileStatus
import com.intellij.openapi.vcs.FileStatusManager
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.replaceService
import com.intellij.ui.ComponentUtil
import com.intellij.ui.SimpleColoredComponent
import com.intellij.ui.speedSearch.SpeedSearchSupply
import com.intellij.util.ui.forceRespectIsShowingClientProperty
import com.intellij.util.ui.withShowingChanged
import java.awt.Color
import java.awt.Component
import java.awt.Container
import java.awt.DefaultKeyboardFocusManager
import java.awt.KeyboardFocusManager
import java.awt.Point
import java.awt.datatransfer.DataFlavor
import java.awt.event.ActionEvent
import java.awt.event.HierarchyEvent
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import javax.swing.JPanel
import javax.swing.JViewport
import javax.swing.KeyStroke
import javax.swing.event.ListDataEvent
import javax.swing.event.ListDataListener
import kotlinx.coroutines.CompletableDeferred

/** The list as someone uses it, kept up to date by the real events. */
class GradleFilesPanelTest : GradleFilesTestCase() {
    private lateinit var panel: GradleFilesPanel
    private val list get() = panel.list
    private var updates = 0
    private var isOnScreen = false

    private val focusManager = object : DefaultKeyboardFocusManager() {
        public override fun setGlobalFocusOwner(component: Component?) = super.setGlobalFocusOwner(component)
    }

    override fun setUp() {
        super.setUp()
        write("settings.gradle.kts", "includeBuild(\"logic\")\n" + modules(1..30))
        write("build.gradle.kts")
        for (n in 1..40) write("m$n/build.gradle.kts")
        write("logic/build.gradle.kts")

        KeyboardFocusManager.setCurrentKeyboardFocusManager(focusManager)
        val makeList = { project: Project, rows: GradleRows ->
            object : GradleFilesList(project, rows) {
                // Nothing has a window in a test.
                override fun isShowing() = isOnScreen
            }
        }
        panel = GradleFilesPanel(project, makeList).also { Disposer.register(testRootDisposable, it) }
        layOut()
        HeadlessDataManager.fallbackToProductionDataManager(testRootDisposable)
        forceRespectIsShowingClientProperty = true
        ComponentUtil.forceMarkAsShowing(panel, true)
        panel.start()
        waitFor("the first list") { list.model.size == 33 }
        layOut()
        list.model.addListDataListener(object : ListDataListener {
            override fun contentsChanged(e: ListDataEvent) { updates++ }
            override fun intervalAdded(e: ListDataEvent) { updates++ }
            override fun intervalRemoved(e: ListDataEvent) { updates++ }
        })
    }

    override fun tearDown() {
        try {
            showOnScreen(false)
            forceRespectIsShowingClientProperty = false
            KeyboardFocusManager.setCurrentKeyboardFocusManager(null)
            project.service<ProjectViewState>().autoscrollToSource = false
            UISettings.getInstance().openInPreviewTabIfPossible = false
            FileEditorManager.getInstance(project).run { openFiles.forEach(::closeFile) }
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    fun `test the file in the editor is selected`() {
        edit("m20/build.gradle.kts")
        assertEquals(listOf(":m20"), selected())
        assertTrue("scrolled to", isInSight(":m20"))

        edit("m3/build.gradle.kts")
        assertEquals(listOf(":m3"), selected())
    }

    fun `test a file that is not listed changes nothing`() {
        edit("m20/build.gradle.kts")
        val top = top()
        write("notes.txt")
        edit("notes.txt")
        assertEquals(listOf(":m20"), selected())
        assertEquals(top, top())
    }

    fun `test a row in sight is selected without scrolling`() {
        scrollTo(100)
        val inSight = labels().last(::isInSight)
        edit("${inSight.removePrefix(":")}/build.gradle.kts")
        assertEquals(listOf(inSight), selected())
        assertEquals(100, top())
    }

    fun `test the selection stays put while the list has the focus`() {
        select(":m2")
        focus(list)
        edit("m25/build.gradle.kts")
        assertEquals(listOf(":m2"), selected())
        assertEquals(0, top())
    }

    fun `test the option turns it off`() {
        val action = ActionManager.getInstance().getAction("nz.adjmunro.toolbelt.gradlefiles.FollowEditor")
        perform(action)
        assertFalse(GradleFilesSettings.getInstance().followEditor)
        edit("m20/build.gradle.kts")
        assertEquals(emptyList<String>(), selected())

        perform(action)
        assertEquals("at once", listOf(":m20"), selected())
        edit("m3/build.gradle.kts")
        assertEquals(listOf(":m3"), selected())
    }

    fun `test the file is selected again once the user is back in its editor`() {
        focus(list)
        edit("m25/build.gradle.kts")
        select(":m2")
        // A popup in between is no reason to move the selection it is about.
        focus(JPanel())
        assertEquals(listOf(":m2"), selected())
        focus(FileEditorManager.getInstance(project).selectedEditors.single().component)
        assertEquals(listOf(":m25"), selected())
    }

    fun `test the file in the editor is selected once it turns up in the list`() {
        edit("m35/build.gradle.kts")
        assertEquals("before it is listed", emptyList<String>(), selected())
        save("settings.gradle.kts", modules(1..35))
        waitFor(":m35 to be listed") { ":m35" in labels() }
        assertEquals("once it is listed", listOf(":m35"), selected())
    }

    fun `test an update keeps the selection and what is in sight`() {
        select(":m15", ":m18")
        scrollTo(200)
        val first = labels().first(::isInSight)
        val offset = rowOf(first).y - top()

        // Above, below and between.
        write("gradle.properties")
        save("settings.gradle.kts", modules(1..32) + "\ninclude(\":m1:a\")".also { write("m1/a/build.gradle.kts") })
        waitFor("the new list") { ":m32" in labels() && ":m1:a" in labels() && "gradle.properties" in labels() }

        assertEquals(listOf(":m15", ":m18"), selected())
        assertEquals("$first moved", offset, rowOf(first).y - top())
    }

    fun `test a file that Git replaced keeps its row selected`() {
        select(":m15")
        delete("m15")
        write("m15/build.gradle.kts")
        // Something to wait for.
        write("gradle.properties")
        waitFor("the update") { "gradle.properties" in labels() }
        assertEquals(listOf(":m15"), selected())
        assertTrue(list.selectedValue.file.file.isValid)
    }

    fun `test files that come and go`() {
        delete("m7/build.gradle.kts")
        waitFor(":m7 to go") { ":m7" !in labels() }

        runWriteAction { file("m8").rename(this, "renamed") }
        waitFor(":m8 to go") { ":m8" !in labels() }

        runWriteAction { file("renamed").move(this, file("m7").also { file("renamed").rename(this, "build-files") }) }
        save("settings.gradle.kts", "include(\":m7:build-files\")")
        waitFor("the moved one") { ":m7:build-files" in labels() }
    }

    fun `test a branch switch, with the delay that users get`() {
        runWriteAction {
            for (n in 31..40) file("m$n/build.gradle.kts").setBinaryContent("// $n".toByteArray())
            for (n in 1..20) file("m$n").delete(this)
        }
        save("settings.gradle.kts", modules(21..40))
        waitFor("the new list") { ":m40" in labels() && ":m1" !in labels() }
        settle()
        assertEquals((21..40).map { ":m$it" }, labels().filter { it.startsWith(":m") })
        // One, unless this machine is so slow that the changes are far apart.
        assertTrue("$updates updates", updates <= 2)
    }

    fun `test changes that come close together are one update`() {
        // The update waits for the last change here, however long this machine takes for all of them.
        val changed = CompletableDeferred<Unit>()
        panel.beforeUpdate = { changed.await() }
        for (n in 1..5) {
            // Each one would change the list by itself.
            delete("m$n")
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            Thread.sleep(20)
        }
        changed.complete(Unit)
        waitFor("the new list") { ":m5" !in labels() }
        settle()
        assertFalse(":m1 is gone from disk", ":m1" in labels())
        assertEquals("updates", 1, updates)
    }

    fun `test an edit to the settings script counts before it is saved`() {
        val document = FileDocumentManager.getInstance().getDocument(file("settings.gradle.kts"))!!
        WriteCommandAction.runWriteCommandAction(project) { document.setText(modules(1..31)) }
        waitFor(":m31") { ":m31" in labels() }
        assertTrue(FileDocumentManager.getInstance().isFileModified(file("settings.gradle.kts")))
    }

    fun `test a script changed outside the IDE`() {
        Files.writeString(Path.of(rootPath, "settings.gradle.kts"), modules(1..31))
        VfsUtil.markDirtyAndRefresh(false, false, false, file("settings.gradle.kts"))
        waitFor(":m31") { ":m31" in labels() }
    }

    fun `test a new build script alone, and a new folder alone`() {
        save("settings.gradle.kts", modules(1..42))
        waitFor(":m40") { ":m40" in labels() }
        write("m41/build.gradle.kts")
        waitFor(":m41") { ":m41" in labels() }

        fixture.addFileToProject("elsewhere/m42/build.gradle.kts", "")
        settle()
        runWriteAction { file("../elsewhere/m42").move(this, file("../sandbox")) }
        waitFor(":m42") { ":m42" in labels() }
    }

    fun `test an update of a project that is in a folder called build`() {
        write("build/shop/settings.gradle.kts", "include(\":app\")")
        link("$rootPath/build/shop")
        waitFor("the other project") { labels() == listOf("settings.gradle.kts") }
        write("build/shop/app/build.gradle.kts")
        waitFor(":app") { ":app" in labels() }
    }

    fun `test nothing is redrawn when nothing in the list changed`() {
        write("m1/src/main/kotlin/Some.kt")
        save("m1/build.gradle.kts", "// A comment")
        save("settings.gradle.kts", "includeBuild(\"logic\")\n// A comment\n" + modules(1..30))
        settle()
        assertEquals(0, updates)
    }

    fun `test a sync updates the list`() {
        sync(SyncedModule(":", ""), SyncedModule(":m31", "m31"))
        waitFor(":m31") { ":m31" in labels() }
    }

    fun `test it only works while it is on screen`() {
        showOnScreen(false)
        write("gradle.properties")
        settle()
        assertEquals(0, updates)

        showOnScreen(true)
        waitFor("the change it missed") { "gradle.properties" in labels() }
    }

    fun `test typing jumps to a module, and to the root script by either name`() {
        select("settings.gradle.kts")
        val search = SpeedSearchSupply.getSupply(list, true)!!
        for ((typed, found) in listOf("root" to "sandbox", "m21" to ":m21", "sandb" to "sandbox", "sett" to "settings.gradle.kts")) {
            search.findAndSelectElement(typed)
            assertEquals(found, selected().single())
        }
    }

    fun `test double click and Enter open the file`() {
        click(":m4", clicks = 1)
        assertEquals("a single click only selects", listOf(":m4"), selected())
        assertNull(edited())
        click(":m4", clicks = 2)
        waitFor("the editor") { edited() == "m4/build.gradle.kts" }

        select(":m5")
        list.getActionForKeyStroke(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0)).actionPerformed(ActionEvent(list, 0, ""))
        waitFor("the other editor") { edited() == "m5/build.gradle.kts" }
    }

    fun `test a single click opens the file if the IDE is set to do that`() {
        project.service<ProjectViewState>().autoscrollToSource = true
        click(":m4", clicks = 1)
        waitFor("the editor") { edited() == "m4/build.gradle.kts" }
    }

    fun `test an update doesn't open the selected file`() {
        project.service<ProjectViewState>().autoscrollToSource = true
        isOnScreen = true
        focus(list)
        select(":m5")
        waitFor("the editor, as moving the selection opens a file") { edited() == "m5/build.gradle.kts" }

        FileEditorManager.getInstance(project).run { openFiles.forEach(::closeFile) }
        write("gradle.properties")
        waitFor("the update") { "gradle.properties" in labels() }
        settle()
        assertEquals(listOf(":m5"), selected())
        assertNull(edited())
    }

    fun `test names have their version control colours`() {
        val changed = file("m2/build.gradle.kts")
        project.replaceService(FileStatusManager::class.java, object : FileStatusManager() {
            override fun getStatus(file: VirtualFile) = if (file == changed) FileStatus.MODIFIED else FileStatus.NOT_CHANGED
            override fun getRecursiveStatus(file: VirtualFile) = getStatus(file)
            override fun fileStatusesChanged() = Unit
            override fun fileStatusChanged(file: VirtualFile?) = Unit
        }, testRootDisposable)
        assertEquals(FileStatus.MODIFIED.color, colourOf(":m2"))
        assertFalse(FileStatus.MODIFIED.color == colourOf(":m3"))
    }

    fun `test a drag from a row onto the name of a build ends when the button is let go`() {
        focus(list)
        val point = middleOf(":m30")
        val heading = list.getCellBounds(32, 32).location.apply { translate(20, 5) }
        list.dispatchEvent(MouseEvent(list, MouseEvent.MOUSE_PRESSED, 0, InputEvent.BUTTON1_DOWN_MASK, point.x, point.y, 1, false, MouseEvent.BUTTON1))
        list.dispatchEvent(MouseEvent(list, MouseEvent.MOUSE_RELEASED, 0, 0, heading.x, heading.y, 1, false, MouseEvent.BUTTON1))
        assertFalse(list.valueIsAdjusting)
    }

    fun `test the name of a build can't be clicked, and right-click selects the row under it`() {
        select(":m2")
        val heading = list.getCellBounds(32, 32).location.apply { translate(20, 5) }
        assertEquals(-1, list.rowAt(heading))
        mouse(heading, MouseEvent.BUTTON1, 1)
        assertEquals(listOf(":m2"), selected())

        mouse(middleOf(":m6"), MouseEvent.BUTTON3, 1)
        assertEquals(listOf(":m6"), selected())
    }

    fun `test Copy Module Path copies what Gradle calls the module`() {
        val action = ActionManager.getInstance().getAction("nz.adjmunro.toolbelt.gradlefiles.CopyModulePath")
        select(":m2", ":m11")
        perform(action)
        assertEquals(":m2\n:m11", clipboard())
        select("sandbox")
        perform(action)
        assertEquals(":", clipboard())
        select("settings.gradle.kts")
        assertFalse(update(action).presentation.isVisible)
    }

    fun `test the menu has the IDE's actions, and they work on the selected file`() {
        select(":m9")
        val context = Utils.createAsyncDataContext(DataManager.getInstance().getDataContext(list))
        val file = file("m9/build.gradle.kts")
        assertEquals(file, context.getData(CommonDataKeys.VIRTUAL_FILE))
        assertEquals(listOf(file), context.getData(CommonDataKeys.VIRTUAL_FILE_ARRAY)?.toList())
        assertEquals(file, inBackground { readAction { context.getData(CommonDataKeys.PSI_FILE)?.virtualFile } })
        assertNotNull(context.getData(CommonDataKeys.NAVIGATABLE_ARRAY)?.singleOrNull())

        val menu = ActionManager.getInstance().getAction("nz.adjmunro.toolbelt.gradlefiles.Popup") as DefaultActionGroup
        val ids = ActionManager.getInstance().let { manager -> menu.getChildren(manager).filterNot { it is Separator }.map(manager::getId) }
        assertEquals(
            listOf(
                "EditSource", "nz.adjmunro.toolbelt.gradlefiles.CopyModulePath", "\$Copy", "CopyPaths", "SplitRevealGroup",
                "VersionControlsGroup", "CompareTwoFiles", "CompareFileWithEditor",
            ),
            ids,
        )
        for (id in listOf("EditSource", "\$Copy", "CopyAbsolutePath", "LocalHistory.ShowHistory")) {
            assertTrue(id, update(ActionManager.getInstance().getAction(id)).presentation.isEnabled)
        }
        perform(ActionManager.getInstance().getAction("CopyAbsolutePath"))
        assertEquals(file.path, clipboard())

        select(":m9", ":m12")
        val several = DataManager.getInstance().getDataContext(list)
        assertEquals(listOf(file, file("m12/build.gradle.kts")), CommonDataKeys.VIRTUAL_FILE_ARRAY.getData(several)?.toList())
        assertEquals(2, CommonDataKeys.NAVIGATABLE_ARRAY.getData(several)?.size)
        assertTrue(update(ActionManager.getInstance().getAction("CompareTwoFiles")).presentation.isEnabled)
    }

    private fun showOnScreen(shown: Boolean) {
        ComponentUtil.forceMarkAsShowing(panel, shown)
        withShowingChanged { panel.dispatchEvent(HierarchyEvent(panel, HierarchyEvent.HIERARCHY_CHANGED, panel, null)) }
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    }

    private fun modules(range: IntRange) = "includeBuild(\"logic\")\ninclude(${range.joinToString { "\":m$it\"" }})"

    private fun labels(): List<String> = (0 until list.model.size).map { list.model.getElementAt(it).file.label }

    private fun selected(): List<String> = list.selectedValuesList.map { it.file.label }

    private fun select(vararg labels: String) {
        list.selectedIndices = labels.map(labels()::indexOf).toIntArray()
    }

    private fun edit(path: String) {
        FileEditorManager.getInstance(project).openFile(file(path), true)
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    }

    /** The file in the editor, from the root of the build. */
    private fun edited(): String? = FileEditorManager.getInstance(project).selectedFiles.firstOrNull()?.path?.removePrefix("$rootPath/")

    private fun layOut() {
        panel.setSize(300, 200)
        fun layOut(component: Component) {
            component.doLayout()
            if (component is Container) component.components.forEach(::layOut)
        }
        repeat(2) { layOut(panel) }
    }

    private fun rowOf(label: String) = labels().indexOf(label).let { list.getCellBounds(it, it) }

    private fun middleOf(label: String) = rowOf(label).let { Point(40, it.y + it.height - 5) }

    private fun isInSight(label: String): Boolean = rowOf(label).let { it.y >= top() && it.y + it.height <= top() + list.parent.height }

    private fun top(): Int = (list.parent as JViewport).viewPosition.y

    private fun scrollTo(y: Int) {
        (list.parent as JViewport).viewPosition = Point(0, y)
    }

    private fun focus(component: Component) {
        component.isFocusable = true
        focusManager.setGlobalFocusOwner(component)
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    }

    private fun colourOf(label: String): Color? {
        val index = labels().indexOf(label)
        val row = list.cellRenderer.getListCellRendererComponent(list, list.model.getElementAt(index), index, false, false) as Container
        return row.components.filterIsInstance<SimpleColoredComponent>().single().iterator().run { next(); textAttributes.fgColor }
    }

    private fun click(label: String, clicks: Int) = mouse(middleOf(label), MouseEvent.BUTTON1, clicks)

    private fun mouse(point: Point, button: Int, clicks: Int) {
        focus(list)
        val mask = InputEvent.getMaskForButton(button)
        for (count in 1..clicks) for (id in listOf(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED, MouseEvent.MOUSE_CLICKED)) {
            val modifiers = if (id == MouseEvent.MOUSE_PRESSED) mask else 0
            list.dispatchEvent(MouseEvent(list, id, System.currentTimeMillis(), modifiers, point.x, point.y, count, false, button))
        }
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    }

    private fun event(action: AnAction): AnActionEvent =
        AnActionEvent.createEvent(action, DataManager.getInstance().getDataContext(list), null, ActionPlaces.POPUP, ActionUiKind.POPUP, null)

    private fun update(action: AnAction): AnActionEvent = event(action).also { ActionUtil.updateAction(action, it) }

    private fun perform(action: AnAction) {
        ActionUtil.performAction(action, update(action))
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    }

    private fun clipboard(): String? = CopyPasteManager.getInstance().getContents(DataFlavor.stringFlavor)

    private fun waitFor(what: String, condition: () -> Boolean) =
        PlatformTestUtil.waitWithEventsDispatching({ "Waited for $what, had ${labels()}" }, condition, 10)

    /** Long enough for an update that shouldn't come. */
    private fun settle() {
        val end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(1500)
        PlatformTestUtil.waitWithEventsDispatching("", { System.nanoTime() > end }, 5)
    }
}
