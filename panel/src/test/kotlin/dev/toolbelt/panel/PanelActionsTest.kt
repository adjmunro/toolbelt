package dev.toolbelt.panel

import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.PlatformDataKeys
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.actionSystem.impl.SimpleDataContext

class PanelActionsTest : PanelTestCase() {
    fun `test the actions are in the menus of a tool window and in the menu bar`() {
        assertContains("ToolWindowContextMenu", "MoveIn", "MoveOut")
        assertContains("TW.ViewModeGroup", "MoveIn", "MoveOut")
        assertContains("ActiveToolwindowGroup", "MoveIn", "MoveOut")
        assertContains("WindowMenu", "Open")
        assertContains("Toolbelt.ControlPanel.Tabs", "NewTab", "RenameTab", "MoveTabLeft", "MoveTabRight", "CloseTab")
    }

    fun `test a tool window's menu offers the one move that makes sense`() {
        assertEquals(listOf("MoveIn"), offered("Project"))
        perform("MoveIn", "Project")
        flush()
        assertEquals("panel LEFT", where("Project"))

        assertEquals(listOf("MoveOut"), offered("Project"))
        assertEquals(listOf("MoveIn"), offered("Gradle"))
        perform("MoveOut", "Project")
        flush()
        assertEquals("main LEFT", where("Project"))
        assertEquals("outside a tool window", emptyList<String>(), offered(null))
    }

    fun `test the tab actions`() {
        val tabActions = listOf("NewTab", "RenameTab", "CloseTab", "NextTab", "PreviousTab", "MoveTabLeft", "MoveTabRight", "Close")
        assertEquals("they are off without a panel", emptyList<String>(), tabActions.filter(::enabled))

        perform("Open")
        assertEquals(listOf("NewTab", "RenameTab", "CloseTab", "Close"), tabActions.filter(::enabled))
        perform("NewTab")
        assertTrue(enabled("MoveTabLeft"))
        assertFalse(enabled("MoveTabRight"))
        perform("MoveTabLeft")
        assertEquals(listOf("Tab 2", "Tab 1"), tabNames)
        perform("NextTab")
        assertEquals("Tab 1", panel.state.current!!.name)
        perform("PreviousTab")
        perform("CloseTab")
        assertEquals(listOf("Tab 1"), tabNames)
        perform("Close")
        assertFalse(panel.isOpen)
    }

    fun `test there is nothing to see with the feature off`() {
        toggle(false)

        assertEquals(emptyList<String>(), offered("Project"))
        for (id in listOf("Open", "NewTab", "NextTab")) assertFalse(id, event(id, null).also { action(id).update(it) }.presentation.isVisible)
        perform("Open")
        assertFalse(panel.isOpen)
    }

    private fun assertContains(group: String, vararg ids: String) {
        val children = (ActionManager.getInstance().getAction(group) as DefaultActionGroup).childActionsOrStubs.map { ActionManager.getInstance().getId(it) }
        assertEquals(ids.toList(), ids.filter { "Toolbelt.ControlPanel.$it" in children })
    }

    private fun action(id: String) = ActionManager.getInstance().getAction("Toolbelt.ControlPanel.$id").also { assertFalse(it is ActionGroup) }

    private fun event(id: String, toolWindow: String?): AnActionEvent {
        val context = SimpleDataContext.builder().add(CommonDataKeys.PROJECT, project)
            .add(PlatformDataKeys.TOOL_WINDOW, toolWindow?.let(manager::getToolWindow)).build()
        return AnActionEvent.createEvent(context, Presentation(), ActionPlaces.TOOLWINDOW_POPUP, com.intellij.openapi.actionSystem.ActionUiKind.NONE, null).also { action(id) }
    }

    private fun offered(toolWindow: String?) = listOf("MoveIn", "MoveOut").filter { id -> event(id, toolWindow).also { action(id).update(it) }.presentation.isEnabledAndVisible }
    private fun enabled(id: String) = event(id, null).also { action(id).update(it) }.presentation.isEnabled
    private fun perform(id: String, toolWindow: String? = null) = action(id).actionPerformed(event(id, toolWindow))
}
