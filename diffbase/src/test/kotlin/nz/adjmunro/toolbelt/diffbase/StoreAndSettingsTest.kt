package nz.adjmunro.toolbelt.diffbase

import com.intellij.configurationStore.deserialize
import com.intellij.configurationStore.serialize
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.options.ConfigurableEP
import com.intellij.openapi.options.colors.ColorSettingsPage
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.util.ui.UIUtil
import java.lang.reflect.Modifier
import javax.swing.JCheckBox

/** What is remembered, and the settings page. */
class StoreAndSettingsTest : BasePlatformTestCase() {
    private val store get() = DiffBaseStore.getInstance(project)

    override fun tearDown() {
        try {
            store.loadState(DiffBaseStore.Data())
            DiffBaseSettings.getInstance().update(DiffBaseSettings.Data())
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    fun `test every base survives being written as text`() {
        val bases = listOf(
            Base.Uncommitted,
            Base.StackParent,
            Base.Commit("0123456789", "Fix the   spaces & <tags>"),
            Base.Commit("0123456789"),
            Base.local("feat/one/two"),
            Base.remote("origin/feat/żółw", Base.Mode.DIRECT),
        )
        assertEquals(bases, bases.map { Base.decode(it.encode()) })
        assertEquals("Fix the   spaces & <tags>", (Base.decode(bases[2].encode()) as Base.Commit).subject)
        for (text in listOf("", "commit", "fork ", "something new")) assertNull(text, Base.decode(text))
    }

    fun `test choices survive a restart`() {
        store.turnOn("/a", "feat/one", Base.local("main"))
        store.turnOn("/a", null, Base.Commit("abc", "Subject"))
        store.turnOff("/a", null)
        val copy = serialize(store.state)!!.deserialize(DiffBaseStore.Data::class.java)
        assertEquals(store.state, copy)
        assertSize(2, copy.choices)
        assertSize(2, copy.recent)
    }

    fun `test off keeps the base for later, and branches and roots don't mix`() {
        store.turnOn("/a", "one", Base.local("main"))
        assertNull(store.active("/b", "one"))
        assertNull(store.active("/a", "two"))
        store.turnOff("/a", "one")
        assertNull(store.active("/a", "one"))
        assertEquals(Base.local("main"), store.last("/a", "one"))
        assertFalse(store.hasActiveBase)
    }

    fun `test recent bases are the newest few, each once`() {
        for (i in 1..10) store.turnOn("/a", "one", Base.Commit("$i"))
        store.turnOn("/a", "one", Base.Commit("8", "again"))
        store.turnOn("/a", "one", Base.Uncommitted)
        assertEquals(listOf("8", "10", "9", "7", "6", "5"), store.recent("/a").map { (it as Base.Commit).hash })
        assertEmpty(store.recent("/b"))
    }

    fun `test the store doesn't grow for ever`() {
        for (i in 1..DiffBaseStore.MAX_BRANCHES + 5) store.turnOn("/a", "$i", Base.Uncommitted)
        assertSize(DiffBaseStore.MAX_BRANCHES, store.branches("/a"))
        assertNull(store.active("/a", "1"))
    }

    fun `test the colour page, and both base schemes have every colour`() {
        val page = ColorSettingsPage.EP_NAME.extensionList.filterIsInstance<DiffColorSettingsPage>().single()
        val tags = page.additionalHighlightingTagToDescriptorMap.orEmpty().keys
        assertNotEmpty(page.colorDescriptors.toList())
        for (tag in tags) assertTrue(tag, "<$tag>" in page.demoText)
        for (name in listOf("Default", "Darcula")) {
            val scheme = EditorColorsManager.getInstance().getScheme(name)!!
            for (descriptor in page.attributeDescriptors) {
                assertNotNull("$name ${descriptor.displayName}", scheme.getAttributes(descriptor.key)?.backgroundColor)
            }
        }
    }

    fun `test the settings page`() {
        val entry = Configurable.APPLICATION_CONFIGURABLE.extensionList.single { it.id == "nz.adjmunro.toolbelt.settings.diffbase" }
        assertEquals("nz.adjmunro.toolbelt.settings", entry.parentId)
        val page = (entry as ConfigurableEP<*>).createConfigurable() as DiffBaseConfigurable
        try {
            val boxes = UIUtil.findComponentsOfType(page.createComponent(), JCheckBox::class.java)
            assertSize(5, boxes)
            page.reset()
            assertFalse(page.isModified)
            boxes.single { it.text.startsWith("Show deleted files") }.isSelected = false
            assertTrue(page.isModified)
            assertEquals(DiffBaseSettings.Data(), DiffBaseSettings.getInstance().state)
            page.apply()
            assertEquals(DiffBaseSettings.Data(ghostFiles = false), DiffBaseSettings.getInstance().state)
        } finally {
            page.disposeUIResources()
        }
    }

    fun `test every setting survives a restart`() {
        val changed = DiffBaseSettings.Data(
            ghostLines = false, wordHighlights = false, scrollbarMarks = false, treeColours = false, ghostFiles = false, maxFileSizeKb = 5,
        )
        // A new setting has to be added here as well.
        for (field in DiffBaseSettings.Data::class.java.declaredFields.filterNot { Modifier.isStatic(it.modifiers) }) {
            assertFalse(field.name, field.get(changed) == field.get(DiffBaseSettings.Data()))
        }
        val file = serialize(changed)!!
        assertSize(6, file.children)
        assertEquals(changed, file.deserialize(DiffBaseSettings.Data::class.java))
    }
}
