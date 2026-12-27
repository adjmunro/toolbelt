package nz.adjmunro.toolbelt.catalogs

import com.intellij.configurationStore.deserialize
import com.intellij.configurationStore.serialize
import com.intellij.openapi.options.Configurable
import com.intellij.ui.components.JBCheckBox
import com.intellij.util.ui.UIUtil
import java.lang.reflect.Modifier
import javax.swing.JComboBox

class CatalogsConfigurableTest : CatalogTestCase() {
    fun `test every control saves its own option`() {
        val page = Configurable.APPLICATION_CONFIGURABLE.extensionList
            .single { it.id == "nz.adjmunro.toolbelt.settings.catalogs" }.createConfigurable()!!
        try {
            val component = page.createComponent()!!
            page.reset()
            assertFalse(page.isModified)
            val expected = mapOf<String, (CatalogsSettings.Data) -> Boolean>(
                "Show what each" to { it.scriptHints }, "Show what the" to { it.dependencyFindings }, "Complete" to { it.completion }, "Show resolved" to { it.resolvedVersions },
                "Offer to copy" to { it.copyDeclaration }, "Offer to sort" to { it.sorting },
                 "Open libraries" to { it.webLinks }, "Mark versions" to { it.updates },
                "Offer pre-releases" to { it.preReleases }, "Allow network" to { it.network },
            )
            val boxes = UIUtil.findComponentsOfType(component, JBCheckBox::class.java)
            assertEquals(expected.size, boxes.size)
            for ((label, option) in expected) {
                val box = boxes.single { it.text.startsWith(label) }
                val before = option(settings.state)
                box.isSelected = !before
                assertTrue(label, page.isModified)
                page.apply()
                assertEquals(label, !before, option(settings.state))
                assertFalse(label, page.isModified)
                box.isSelected = before
                page.apply()
                assertEquals("$label changes nothing else", CatalogsSettings.Data(), settings.state)
            }
            UIUtil.findComponentsOfType(component, JComboBox::class.java).single().selectedItem = BrowserTarget.MVN_REPOSITORY
            page.apply()
            assertEquals(BrowserTarget.MVN_REPOSITORY, settings.state.browserTarget)
        } finally {
            page.disposeUIResources()
        }
    }

    fun `test every option survives a restart`() {
        val defaults = CatalogsSettings.Data()
        val changed = CatalogsSettings.Data(
            scriptHints = false, dependencyFindings = false, completion = false, updates = false, webLinks = false, resolvedVersions = false,
            copyDeclaration = false, sorting = false, network = false, preReleases = true, browserTarget = BrowserTarget.MVN_REPOSITORY,
        )
        // So that a new option can't be forgotten here.
        for (field in CatalogsSettings.Data::class.java.declaredFields.filter { !Modifier.isStatic(it.modifiers) }) {
            assertFalse(field.name, field.get(defaults) == field.get(changed))
        }
        assertEquals(changed, serialize(changed)?.deserialize(CatalogsSettings.Data::class.java))
    }
}
