package nz.adjmunro.toolbelt.mismatch

import com.intellij.configurationStore.deserialize
import com.intellij.configurationStore.serialize
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.options.ConfigurableEP
import com.intellij.openapi.options.colors.ColorSettingsPage
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.util.ui.UIUtil
import javax.swing.JCheckBox
import javax.swing.JTextField

class SettingsPageTest : BasePlatformTestCase() {
    override fun tearDown() {
        try {
            MismatchSettings.getInstance().loadState(MismatchSettings.Data())
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    fun `test the page sits under Toolbelt and changes the settings`() {
        val entry = Configurable.APPLICATION_CONFIGURABLE.extensionList.single { it.id == "nz.adjmunro.toolbelt.settings.mismatch" }
        assertEquals("nz.adjmunro.toolbelt.settings", entry.parentId)
        val page = (entry as ConfigurableEP<*>).createConfigurable()!!
        try {
            val component = page.createComponent()!!
            page.reset()
            val boxes = UIUtil.findComponentsOfType(component, JCheckBox::class.java).associateBy { it.text }
            val nullability = boxes.getValue("Show hints when only the nullability differs")
            val names = boxes.getValue("Name the type parameter that differs")
            val length = UIUtil.findComponentsOfType(component, JTextField::class.java).single()
            assertEquals(listOf(true, true, "80"), listOf(nullability.isSelected, names.isSelected, length.text))
            assertFalse(page.isModified)

            nullability.isSelected = false
            length.text = "50"
            assertTrue(page.isModified)
            page.apply()
            assertEquals(MismatchSettings.Data(nullability = false, nameParameters = true, maxLength = 50), MismatchSettings.getInstance().state)

            nullability.isSelected = true
            names.isSelected = false
            page.apply()
            assertEquals(MismatchSettings.Data(nullability = true, nameParameters = false, maxLength = 50), MismatchSettings.getInstance().state)

            names.isSelected = true
            page.reset()
            assertFalse("reset drops what was not applied", names.isSelected)
        } finally {
            page.disposeUIResources()
        }
    }

    fun `test the settings survive being saved and loaded`() {
        val changed = MismatchSettings.Data(nullability = false, nameParameters = false, maxLength = 42)
        assertEquals(changed, serialize(changed)!!.deserialize(MismatchSettings.Data::class.java))
    }

    fun `test the colours can be changed, and the sample shows each`() {
        val page = ColorSettingsPage.EP_NAME.extensionList.filterIsInstance<MismatchColorSettingsPage>().single()
        val tags = page.additionalHighlightingTagToDescriptorMap
        assertEquals(page.attributeDescriptors.map { it.key }.toSet(), tags.values.toSet())
        for (tag in tags.keys) assertTrue(tag, "<$tag>" in page.demoText)
    }
}
