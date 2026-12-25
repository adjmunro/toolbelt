package nz.adjmunro.toolbelt.palette

import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.PlatformDataKeys
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.keymap.KeymapManager

class PaletteActionsTest : PaletteTestCase() {
    fun `test the actions are in the menus of a tool window and in the menu bar`() {
        assertContains("ToolWindowContextMenu", "MoveIn", "MoveOut")
        assertContains("TW.ViewModeGroup", "MoveIn", "MoveOut")
        assertContains("ActiveToolwindowGroup", "MoveIn", "MoveOut")
        assertContains("WindowMenu", "Menu")
        assertContains("Toolbelt.Palette.Menu", "New", "List", "NextTab", "PreviousTab", "Close")
        assertContains("Toolbelt.Palette.Tabs", "NewTab", "RenameTab", "MoveTabLeft", "MoveTabRight", "CloseTab")
    }

    fun `test a tool window's menu offers the one move that makes sense`() {
        assertEquals(listOf("MoveIn"), offered("Project"))
        perform("MoveIn", "Project")
        flush()
        assertEquals("palette", where("Project"))

        assertEquals(listOf("MoveOut"), offered("Project"))
        assertEquals(listOf("MoveIn"), offered("Gradle"))
        perform("MoveOut", "Project")
        flush()
        assertEquals("main LEFT", where("Project"))
        assertEquals("outside a tool window", emptyList<String>(), offered(null))
    }

    fun `test the tab actions work on the palette that has the focus`() {
        val tabActions = listOf("NewTab", "RenameTab", "CloseTab", "NextTab", "PreviousTab", "MoveTabLeft", "MoveTabRight", "Close")
        assertEquals("they are off without a palette", emptyList<String>(), tabActions.filter(::enabled))

        start(listOf("Project", "*Terminal"), listOf("Gradle"))
        assertEquals("the one used last, if none has it", listOf("NewTab", "RenameTab", "CloseTab", "Close"), tabActions.filter(::enabled))
        windows[0].active = true
        assertEquals(tabActions - "MoveTabRight", tabActions.filter(::enabled))
        perform("MoveTabLeft")
        assertEquals("[*Terminal, Project] [*Gradle]", shown)
        perform("MoveTabRight")
        assertEquals("[Project, *Terminal] [*Gradle]", shown)
        perform("NextTab")
        assertEquals("[*Project, Terminal] [*Gradle]", shown)
        perform("NewTab")
        assertEquals("[Project, Terminal, *-] [*Gradle]", shown)
        perform("PreviousTab")
        perform("CloseTab")
        assertEquals("[Project, *-] [*Gradle]", shown)
        perform("Close")
        assertEquals("closed [Project, *-] [*Gradle]", shown)
    }

    fun `test the menu lists the palettes, to go to one or open it again`() {
        start(listOf("(Project | Terminal)"), listOf("Gradle"))
        assertEquals(listOf("Gradle", "Project, Terminal"), list().map { it.templateText })
        palettes.close(1)

        val closed = list().single { it.templateText == "Reopen Project, Terminal" }
        closed.actionPerformed(event("New", null))
        assertEquals("[*(Project | Terminal)] [*Gradle]", shown)

        perform("New")
        assertEquals("[*(Project | Terminal)] [*Gradle] [*-]", shown)
    }

    fun `test no action has a shortcut of its own`() {
        val ids = ActionManager.getInstance().getActionIdList("Toolbelt.Palette.")
        assertTrue("$ids", ids.size > 10)
        assertEquals(emptyList<String>(), ids.filter { KeymapManager.getInstance().activeKeymap.getShortcuts(it).isNotEmpty() })
    }

    fun `test there is nothing to see with the feature off`() {
        toggle(false)
        assertEquals(emptyList<String>(), offered("Project"))
        assertEquals(emptyList<AnAction>(), list())
        for (id in listOf("New", "NewTab", "NextTab")) assertFalse(id, event(id, null).also { action(id).update(it) }.presentation.isVisible)
        perform("New")
        assertEquals("", shown)
    }

    private fun list(): List<AnAction> = (action("List") as ActionGroup).getChildren(event("List", null)).toList()

    private fun assertContains(group: String, vararg ids: String) {
        val children = (ActionManager.getInstance().getAction(group) as DefaultActionGroup).childActionsOrStubs.map { ActionManager.getInstance().getId(it) }
        assertEquals(ids.toList(), ids.filter { "Toolbelt.Palette.$it" in children })
    }

    private fun action(id: String) = ActionManager.getInstance().getAction("Toolbelt.Palette.$id")

    private fun event(id: String, toolWindow: String?): AnActionEvent {
        val context = SimpleDataContext.builder().add(CommonDataKeys.PROJECT, project)
            .add(PlatformDataKeys.TOOL_WINDOW, toolWindow?.let(manager::getToolWindow)).build()
        return AnActionEvent.createEvent(action(id), context, Presentation(), ActionPlaces.TOOLWINDOW_POPUP, ActionUiKind.NONE, null)
    }

    private fun offered(toolWindow: String?) = listOf("MoveIn", "MoveOut").filter { id -> event(id, toolWindow).also { action(id).update(it) }.presentation.isEnabledAndVisible }
    private fun enabled(id: String) = event(id, null).also { action(id).update(it) }.presentation.isEnabled
    private fun perform(id: String, toolWindow: String? = null) = action(id).actionPerformed(event(id, toolWindow))
}
