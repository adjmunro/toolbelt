package nz.adjmunro.toolbelt.blame

import com.intellij.configurationStore.deserialize
import com.intellij.configurationStore.serialize
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.options.ConfigurableEP
import com.intellij.openapi.wm.impl.status.TextPanel
import com.intellij.openapi.wm.impl.status.widget.StatusBarWidgetsManager
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.ui.components.JBRadioButton
import com.intellij.util.ui.UIUtil
import nz.adjmunro.toolbelt.core.ToolbeltSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import javax.swing.JCheckBox
import javax.swing.JTextField

/** The feature toggle, the settings page and the status bar widget. */
class BlameSwitchesTest : GitBlameTestCase() {
    private val ada = "Ada, 3 weeks ago · Add the file"
    private lateinit var editor: Editor

    private fun openBlamedFile() {
        write("a.txt", "one\ntwo\n")
        commit("Add the file", daysAgo = 21)
        openProject()
        editor = open("a.txt")
        waitForBlame(editor, ada)
    }

    fun `test turning the feature off clears everything at once and on brings it back`() {
        openBlamedFile()
        assertNotNull(copyRefPresentation(editor))

        runInEdtAndWait {
            ToolbeltSettings.getInstance().setEnabled(BlameFeature.id, false)
            // In the same event, with no pause.
            assertEmpty(editor.blameInlays())
            assertNull(statusText())
        }
        assertFalse(copyRefPresentation(editor).isVisible)
        assertFalse("not offered in the status bar menu either", widgetFactory().isAvailable(project))

        editor.moveTo(1)
        letEverythingSettle()
        assertNull(editor.inlineBlame())

        ToolbeltSettings.getInstance().setEnabled(BlameFeature.id, true)
        waitForBlame(editor, ada)
        assertTrue(copyRefPresentation(editor).isVisible)
        assertTrue(widgetFactory().isAvailable(project))
    }

    fun `test inline off keeps the status bar and the menu entry`() {
        openBlamedFile()

        runInEdtAndWait {
            BlameSettings.getInstance().change { it.copy(inline = false) }
            assertEmpty(editor.blameInlays())
        }
        editor.moveTo(1)
        letEverythingSettle()

        assertNull(editor.inlineBlame())
        assertEquals(ada, statusText())
        assertTrue(copyRefPresentation(editor).isVisible)

        BlameSettings.getInstance().change { it.copy(inline = true) }
        waitForBlame(editor, ada)
    }

    fun `test the settings page changes the text on Apply`() {
        openBlamedFile()
        val page = Configurable.APPLICATION_CONFIGURABLE.extensionList.single { it.id == "nz.adjmunro.toolbelt.settings.blame" }
            .also { assertEquals("nz.adjmunro.toolbelt.settings", it.parentId) }
            .let { (it as ConfigurableEP<*>).createConfigurable() as BlameConfigurable }
        runInEdtAndWait {
            try {
                val component = page.createComponent()
                page.reset()
                assertFalse(page.isModified)
                fun box(text: String) = UIUtil.findComponentsOfType(component, JCheckBox::class.java).single { it.text == text }

                box("Author").isSelected = false
                UIUtil.findComponentsOfType(component, JTextField::class.java).single().text = "10"
                assertTrue(page.isModified)
                assertEquals("nothing changes before Apply", ada, editor.inlineBlame())
                page.apply()
                assertEquals("3 weeks ago · Add the f…", editor.inlineBlame())
                assertFalse(page.isModified)

                box("First line of the commit message").isSelected = false
                UIUtil.findComponentsOfType(component, JBRadioButton::class.java).last().isSelected = true
                page.apply()
                val commit = shownBlame() as LineBlame.Committed
                assertEquals(BlameText.absolute(commit.date), editor.inlineBlame())

                box("Date").isSelected = false
                page.apply()
                assertNull("no fields left to show", editor.inlineBlame())
                assertNull(statusText())
            } finally {
                page.disposeUIResources()
            }
        }
    }

    fun `test every setting survives being saved and loaded`() {
        val changed = BlameSettings.Data(
            inline = false,
            relativeDates = false,
            showAuthor = false,
            showDate = false,
            showMessage = false,
            maxMessageLength = 20,
        )
        for (field in BlameSettings.Data::class.java.declaredFields) {
            field.isAccessible = true
            assertFalse("${field.name} needs a changed value here", field.get(changed) == field.get(BlameSettings.Data()))
        }

        val xml = checkNotNull(serialize(changed))

        assertEquals(changed, xml.deserialize(BlameSettings.Data::class.java))
    }

    fun `test the settings page and the status bar menu share one switch`() {
        assertTrue("on by default", StatusBarSwitch.isOn)
        val page = BlameConfigurable()
        runInEdtAndWait {
            try {
                val component = page.createComponent()
                page.reset()
                UIUtil.findComponentsOfType(component, JCheckBox::class.java).single { it.text == "In the status bar" }.isSelected = false
                page.apply()
                val menu = com.intellij.openapi.wm.impl.status.widget.StatusBarWidgetSettings.getInstance()
                assertFalse(menu.isEnabled(widgetFactory()))

                menu.setEnabled(widgetFactory(), true)
                page.reset()
                assertTrue(StatusBarSwitch.isOn)
            } finally {
                StatusBarSwitch.isOn = true
                page.disposeUIResources()
            }
        }
    }

    fun `test the status bar widget follows the caret and hides when there is nothing to say`() {
        val factory = widgetFactory()
        assertEquals("Git Blame", factory.displayName)
        assertTrue(factory.isConfigurable)
        val scope = CoroutineScope(SupervisorJob())
        try {
            val panel = runInEdtAndGet { (factory.createWidget(project, scope) as BlameWidget).component as TextPanel }
            assertFalse(panel.isVisible)

            openBlamedFile()
            waitFor("widget text", ada) { panel.text }
            assertTrue(panel.isVisible)
            assertTrue(git("rev-parse", "--short=8", "HEAD") in panel.toolTipText.orEmpty())

            editor.moveTo(2)
            waitFor("widget visibility", false) { panel.isVisible }
        } finally {
            scope.cancel()
        }
    }

    private fun widgetFactory() =
        checkNotNull(project.service<StatusBarWidgetsManager>().getWidgetFactories().find { it.id == "nz.adjmunro.toolbelt.blame" })
}
