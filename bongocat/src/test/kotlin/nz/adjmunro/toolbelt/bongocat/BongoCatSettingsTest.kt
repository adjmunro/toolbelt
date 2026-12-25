package nz.adjmunro.toolbelt.bongocat

import com.intellij.configurationStore.deserialize
import com.intellij.configurationStore.serialize
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.options.ConfigurableEP
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.util.ui.UIUtil
import javax.swing.JCheckBox
import javax.swing.JSpinner

class BongoCatSettingsTest : BasePlatformTestCase() {
    private val settings get() = BongoCatSettings.getInstance()

    override fun tearDown() {
        try {
            settings.loadState(BongoCatSettings.Data())
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    fun `test the page under Toolbelt changes all three settings`() {
        val entry = Configurable.APPLICATION_CONFIGURABLE.extensionList.single { it.id == "nz.adjmunro.toolbelt.settings.bongocat" }
        assertEquals("nz.adjmunro.toolbelt.settings", entry.parentId)
        val page = (entry as ConfigurableEP<*>).createConfigurable() as Configurable
        try {
            val panel = page.createComponent()!!
            page.reset()
            val (size, opacity) = UIUtil.findComponentsOfType(panel, JSpinner::class.java)
            val bam = UIUtil.findComponentsOfType(panel, JCheckBox::class.java).single()
            assertEquals(listOf(100, 100, true), listOf(size.value, opacity.value, bam.isSelected))

            size.value = 150
            opacity.value = 40
            bam.isSelected = false
            page.apply()

            assertEquals(BongoCatSettings.Data(size = 150, opacity = 40, bam = false), settings.state)
        } finally {
            page.disposeUIResources()
        }
    }

    fun `test settings survive being saved, and silly ones are reined in`() {
        val changed = BongoCatSettings.Data(size = 9000, opacity = -3, bam = false)

        settings.loadState(serialize(changed)!!.deserialize(BongoCatSettings.Data::class.java))

        assertEquals(changed, settings.state)
        assertEquals(200, settings.size)
        assertEquals(10, settings.opacity)
    }
}
