package nz.adjmunro.toolbelt.expectactual

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import java.awt.datatransfer.DataFlavor
import java.awt.event.MouseEvent

/** The window's filters, columns and export, filled by a real scan. */
class ExpectActualPanelTest : KmpTestCase() {
    private lateinit var panel: ExpectActualPanel

    override fun setUp() {
        super.setUp()
        addFile("shared/commonMain/a/Platform.kt", "package a\n\nexpect fun platformName(): String\nexpect class Clock { fun now(): Long }")
        addFile("shared/iosMain/a/Platform.ios.kt", "package a\nactual fun platformName() = \"\"\nactual class Clock")
        for (target in listOf("jvm", "android")) {
            addFile("shared/${target}Main/a/Platform.$target.kt", "package a\nactual fun platformName() = \"\"\nactual class Clock { actual fun now() = 1L }")
        }
        addFile("core/commonMain/b/Log.kt", "package b\nexpect fun log(text: String = \"`\")")
        addFile("core/jsMain/b/Log.js.kt", "package b\nactual fun log(text: String) {}")

        panel = runInEdtAndGet { ExpectActualPanel(project).also { Disposer.register(testRootDisposable, it) } }
        timeoutRunBlocking { panel.model.update() }
        runInEdtAndWait { panel.show(panel.model.state.value) }
    }

    fun `test one row per expect and one column per target`() {
        assertEquals(listOf("Declaration", "Module", "android", "iosArm64", "iosSimulatorArm64", "js", "jvm"), columns())
        assertEquals(listOf("log(text: String = \"`\")", "platformName(): String", "Clock", "Clock.now(): Long"), labels())
    }

    fun `test filters combine, and columns shrink to what is shown`() {
        filter(RowFilter(name = "PLATFORM"))
        assertEquals(listOf("platformName(): String"), labels())

        filter(RowFilter(missingOnly = true))
        assertEquals(listOf("log(text: String = \"`\")", "Clock.now(): Long"), labels())

        filter(RowFilter(gradleProject = ":core", missingOnly = true))
        assertEquals(listOf("log(text: String = \"`\")"), labels())
        assertEquals(listOf("Declaration", "Module", "android", "js", "jvm"), columns())
    }

    fun `test the filters survive a refresh`() {
        filter(RowFilter(name = "clock", gradleProject = ":shared"))
        runInEdtAndWait { panel.show(panel.model.state.value.copy(phase = ExpectActualState.Phase.SCANNING)) }

        assertEquals(RowFilter(name = "clock", gradleProject = ":shared"), panel.filter)
        assertEquals(listOf("Clock", "Clock.now(): Long"), labels())
    }

    fun `test the copy button puts the filtered view on the clipboard as Markdown`() {
        filter(RowFilter(missingOnly = true))

        runInEdtAndWait { perform("CopyMarkdown") }

        assertEquals(
            """
            # Kotlin expect declarations and missing actuals

            2 of 4 shown, filtered by missing only.

            ## :core

            Targets: android, js, jvm

            - `` expect fun log(text: String = "`") `` core/src/commonMain/kotlin/b/Log.kt:2, missing: android, jvm

            ## :shared

            Targets: android, iosArm64, iosSimulatorArm64, jvm

            - `fun now(): Long` in `Clock` shared/src/commonMain/kotlin/a/Platform.kt:4, missing: iosArm64, iosSimulatorArm64

            """.trimIndent(),
            CopyPasteManager.getInstance().getContents<String>(DataFlavor.stringFlavor),
        )
    }

    fun `test the export names every filter, and says which rows are complete`() {
        filter(RowFilter(name = " PlatformName ", gradleProject = ":shared"))

        assertEquals(
            """
            # Kotlin expect declarations and missing actuals

            1 of 4 shown, filtered by name contains `PlatformName`, module `:shared`.

            ## :shared

            Targets: android, iosArm64, iosSimulatorArm64, jvm

            - `expect fun platformName(): String` shared/src/commonMain/kotlin/a/Platform.kt:3, complete

            """.trimIndent(),
            panel.markdown(),
        )
        filter(RowFilter())
        assertTrue(panel.markdown().lines()[2] == "4 of 4 shown.")
    }

    fun `test Create Missing Actuals handles every selected declaration and leaves members alone`() {
        addFile("shared/iosMain/c/More.kt", "package c\nexpect fun one()\nexpect fun two()\nexpect fun other()")
        timeoutRunBlocking { panel.model.update() }
        runInEdtAndWait { panel.show(panel.model.state.value) }
        val before = textOf("shared/iosMain/a/Platform.ios.kt")

        select("Clock.now(): Long")
        assertFalse("a member alone", isEnabled("CreateActuals"))
        select("platformName(): String")
        assertFalse("nothing missing", isEnabled("CreateActuals"))
        select("Clock.now(): Long", "one()", "two()")
        assertTrue(isEnabled("CreateActuals"))

        val scope = CoroutineScope(Dispatchers.Default)
        panel.uiScope = scope
        try {
            runInEdtAndWait {
                perform("CreateActuals")
                PlatformTestUtil.waitWithEventsDispatching("no stubs", { findFile("shared/iosSimulatorArm64Main/c/More.iosSimulatorArm64.kt") != null }, 10)
            }
        } finally {
            scope.cancel()
        }

        for (target in listOf("iosArm64", "iosSimulatorArm64")) {
            val stubs = textOf("shared/${target}Main/c/More.$target.kt")
            assertEquals(stubs, listOf("one", "two"), Regex("actual fun (\\w+)").findAll(stubs).map { it.groupValues[1] }.toList())
        }
        assertEquals(before, textOf("shared/iosMain/a/Platform.ios.kt"))
    }

    private fun select(vararg labels: String) = runInEdtAndWait {
        panel.table.clearSelection()
        labels().forEachIndexed { index, label -> if (label in labels) panel.table.addRowSelectionInterval(index, index) }
        assertEquals(labels.toSet(), panel.selectedRows.map { it.label }.toSet())
    }

    private fun event(action: AnAction) = AnActionEvent.createEvent(
        action, SimpleDataContext.getSimpleContext(ExpectActualPanel.PANEL, panel), null, "test", ActionUiKind.TOOLBAR, null,
    )

    private fun action(name: String) = ActionManager.getInstance().getAction("nz.adjmunro.toolbelt.expectactual.$name")

    private fun isEnabled(name: String): Boolean = runInEdtAndGet { action(name).let { action -> event(action).also(action::update).presentation.isEnabled } }

    private fun perform(name: String) = action(name).let { it.actionPerformed(event(it)) }

    fun `test a click on a target opens its actual, and a double click elsewhere the expect`() {
        val scope = CoroutineScope(Dispatchers.Default)
        panel.uiScope = scope
        try {
            filter(RowFilter(name = "platformName"))
            click(column = columns().indexOf("iosArm64"), clicks = 1)
            assertOpens("Platform.ios.kt")
            click(column = columns().indexOf("jvm"), clicks = 1)
            assertOpens("Platform.jvm.kt")
            click(column = 0, clicks = 1)
            click(column = 0, clicks = 2)
            assertOpens("Platform.kt")

            // A missing member opens the class it belongs in, and a missing actual has nowhere to go but the expect.
            filter(RowFilter(name = "now"))
            click(column = columns().indexOf("iosArm64"), clicks = 1)
            assertOpens("Platform.ios.kt")
            filter(RowFilter(name = "log"))
            click(column = columns().indexOf("android"), clicks = 2)
            assertOpens("Log.kt")
        } finally {
            scope.cancel()
        }
    }

    private fun click(column: Int, clicks: Int) = runInEdtAndWait {
        val table = panel.table
        table.size = table.preferredSize
        table.doLayout()
        val cell = table.getCellRect(0, column, true)
        table.dispatchEvent(MouseEvent(table, MouseEvent.MOUSE_CLICKED, 0, 0, cell.x + 5, cell.y + 5, clicks, false, MouseEvent.BUTTON1))
    }

    private fun assertOpens(name: String) = runInEdtAndWait {
        PlatformTestUtil.waitWithEventsDispatching("$name should open", {
            FileEditorManager.getInstance(project).selectedFiles.singleOrNull()?.name == name
        }, 10)
    }

    private fun filter(filter: RowFilter) = runInEdtAndWait { panel.setFilter(filter) }

    private fun labels() = (0 until panel.table.rowCount).map { (panel.table.getValueAt(it, 0) as ExpectRow).label }

    private fun columns() = (0 until panel.table.columnCount).map(panel.table::getColumnName)
}
