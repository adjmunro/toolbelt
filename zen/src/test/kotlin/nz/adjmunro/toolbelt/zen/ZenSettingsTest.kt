package nz.adjmunro.toolbelt.zen

import com.intellij.configurationStore.deserialize
import com.intellij.configurationStore.serialize
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.options.ConfigurableEP
import com.intellij.openapi.actionSystem.Toggleable
import com.intellij.testFramework.TestActionEvent
import com.intellij.util.ui.UIUtil
import nz.adjmunro.toolbelt.core.ToolbeltSettings
import javax.swing.JCheckBox

class ZenSettingsTest : ZenTestCase() {
    fun `test the page under Toolbelt changes every setting`() {
        val entry = Configurable.APPLICATION_CONFIGURABLE.extensionList.single { it.id == "nz.adjmunro.toolbelt.settings.zen" }
        assertEquals("nz.adjmunro.toolbelt.settings", entry.parentId)
        val page = (entry as ConfigurableEP<*>).createConfigurable() as Configurable
        try {
            val panel = page.createComponent()!!
            page.reset()
            val boxes = UIUtil.findComponentsOfType(panel, JCheckBox::class.java)
            assertEquals(listOf(true, false, false), boxes.map { it.isSelected })
            assertEquals("Double Esc turns zen mode on and off", boxes[0].text)

            // One at a time, so two that are swapped can't go unnoticed.
            boxes[0].isSelected = false
            page.apply()
            assertEquals(ZenSettings.Data(doubleEscape = false), settings.state)
            boxes[1].isSelected = true
            page.apply()
            assertEquals(ZenSettings.Data(doubleEscape = false, revealBars = true), settings.state)
            boxes[2].isSelected = true
            page.apply()
            assertEquals(ZenSettings.Data(doubleEscape = false, revealBars = true, hideTabs = true), settings.state)
        } finally {
            page.disposeUIResources()
        }
    }

    fun `test settings survive being saved`() {
        val changed = ZenSettings.Data(doubleEscape = false, revealBars = true, hideTabs = true)

        assertEquals(changed, serialize(changed)!!.deserialize(ZenSettings.Data::class.java))
    }

    fun `test the list of hidden tool windows survives being saved`() {
        val hidden = ZenToolWindows.Data(listOf("Project", "Run"))

        assertEquals(hidden, serialize(hidden)!!.deserialize(ZenToolWindows.Data::class.java))
    }

    fun `test the menu item switches zen mode on and off`() {
        val item = menuItem("nz.adjmunro.toolbelt.zen.Toggle")
        assertEquals("Toolbelt Zen Mode", item.templateText)
        val event = TestActionEvent.createTestEvent(item)
        item.update(event)
        assertFalse(Toggleable.isSelected(event.presentation))

        item.actionPerformed(event)
        waitFor("zen mode to start") { zen.isOn }
        item.update(event)
        assertTrue(Toggleable.isSelected(event.presentation))

        item.actionPerformed(event)
        assertFalse(zen.isOn)
    }

    fun `test the reveal action is only there in zen mode`() {
        val item = menuItem("nz.adjmunro.toolbelt.zen.Reveal")
        assertFalse(updated(item).presentation.isEnabledAndVisible)

        enter()
        assertTrue(updated(item).presentation.isEnabledAndVisible)
        item.actionPerformed(updated(item))
        assertTrue(zen.isRevealed)
    }

    fun `test both are gone when the feature is off`() {
        ToolbeltSettings.getInstance().setEnabled(ZenFeature.id, false)

        val toggle = updated(menuItem("nz.adjmunro.toolbelt.zen.Toggle")).presentation
        assertFalse(toggle.isVisible)
        assertFalse(toggle.isEnabled)
        assertFalse(updated(menuItem("nz.adjmunro.toolbelt.zen.Reveal")).presentation.isEnabledAndVisible)
    }

    private fun updated(item: AnAction): AnActionEvent = TestActionEvent.createTestEvent(item).also(item::update)

    /** Found from the View menu, which is all there is to click on once the toolbar is hidden. */
    private fun menuItem(id: String): AnAction {
        val actions = ActionManager.getInstance()
        fun contains(group: AnAction, wanted: AnAction): Boolean =
            group == wanted || group is DefaultActionGroup && group.getChildren(actions).any { contains(it, wanted) }

        val item = actions.getAction(id)
        assertTrue(contains(actions.getAction("ViewAppearanceGroup"), item))
        return item
    }
}
