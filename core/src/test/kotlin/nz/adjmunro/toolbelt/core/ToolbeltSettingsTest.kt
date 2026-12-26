package nz.adjmunro.toolbelt.core

import com.intellij.configurationStore.deserialize
import com.intellij.configurationStore.serialize
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.options.ConfigurableEP
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.util.ref.GCWatcher
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import javax.swing.JCheckBox

class ToolbeltSettingsTest : BasePlatformTestCase() {
    private object Alpha : Feature("alpha")
    private object Beta : Feature("beta")

    private val settings get() = ToolbeltSettings.getInstance()

    override fun setUp() {
        super.setUp()
        ExtensionTestUtil.maskExtensions(
            FeatureBean.EP_NAME,
            listOf(bean("beta", "Beta feature"), bean("alpha", "Alpha feature")),
            testRootDisposable,
        )
    }

    override fun tearDown() {
        try {
            settings.loadState(ToolbeltSettings.Data())
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    fun `test features are on by default`() {
        assertTrue(Alpha.isEnabled)
    }

    fun `test turning one feature off leaves the others on`() {
        settings.setEnabled("alpha", false)

        assertFalse(Alpha.isEnabled)
        assertTrue(Beta.isEnabled)
    }

    fun `test whoever follows a feature hears about it now and after each flip, until they stop`() {
        val heard = ArrayList<Boolean>()
        settings.setEnabled("alpha", false)
        val following = CoroutineScope(Dispatchers.Unconfined).launch { Alpha.enabled().collect { heard += it } }
        settings.setEnabled("beta", false)
        settings.setEnabled("alpha", true)
        following.cancel()
        settings.setEnabled("alpha", false)
        assertEquals(listOf(false, true), heard)
    }

    fun `test a flip that is heard late says how it is now`() {
        val heard = ArrayList<Boolean>()
        val following = CoroutineScope(Dispatchers.Unconfined).launch { Alpha.enabled().collect { heard += it } }
        settings.setEnabled("alpha", false)
        // The news of the flip before, from another thread.
        ApplicationManager.getApplication().messageBus.syncPublisher(FeatureToggleListener.TOPIC).featureToggled("alpha", true)
        following.cancel()
        assertEquals(listOf(true, false), heard)
    }

    fun `test nothing is left listening once someone stops following a feature`() {
        fun followAndStop(): GCWatcher {
            // Whatever still listens for it holds on to it.
            val feature = object : Feature("gamma") {}
            CoroutineScope(Dispatchers.Unconfined).launch { feature.enabled().collect { } }.cancel()
            return GCWatcher.tracking(feature)
        }
        followAndStop().ensureCollected()
    }

    fun `test disabled features survive being saved and loaded`() {
        settings.setEnabled("alpha", false)

        val xml = serialize(settings.state)!!
        settings.loadState(ToolbeltSettings.Data())
        assertTrue(Alpha.isEnabled)
        settings.loadState(xml.deserialize(ToolbeltSettings.Data::class.java))

        assertFalse(Alpha.isEnabled)
        assertTrue(Beta.isEnabled)
    }

    fun `test a feature hears only its own real changes`() {
        val heard = mutableListOf<Boolean>()
        Alpha.onToggle(testRootDisposable) { heard += it }

        settings.setEnabled("alpha", true)
        settings.setEnabled("beta", false)
        settings.setEnabled("alpha", false)
        settings.setEnabled("alpha", false)
        settings.setEnabled("alpha", true)

        assertEquals(listOf(false, true), heard)
    }

    fun `test a listener stops with its parent`() {
        val parent = Disposer.newDisposable(testRootDisposable)
        val heard = mutableListOf<Boolean>()
        Alpha.onToggle(parent) { heard += it }

        Disposer.dispose(parent)
        settings.setEnabled("alpha", false)

        assertEmpty(heard)
    }

    fun `test the settings page lists features by name and applies a change`() {
        val heard = mutableListOf<Boolean>()
        Alpha.onToggle(testRootDisposable) { heard += it }
        val page = ToolbeltConfigurable()
        try {
            val boxes = UIUtil.findComponentsOfType(page.createComponent(), JCheckBox::class.java)
            page.reset()
            assertEquals(listOf("Alpha feature", "Beta feature"), boxes.map { it.text })
            assertTrue(boxes.all { it.isSelected })

            boxes.first().isSelected = false
            assertTrue(page.isModified)
            assertTrue("nothing changes before Apply", Alpha.isEnabled)
            page.apply()

            assertFalse(Alpha.isEnabled)
            assertTrue(Beta.isEnabled)
            assertEquals(listOf(false), heard)
        } finally {
            page.disposeUIResources()
        }
    }

    fun `test the page is registered under Tools`() {
        val page = Configurable.APPLICATION_CONFIGURABLE.extensionList.single { it.id == "nz.adjmunro.toolbelt.settings" }

        assertEquals("tools", page.parentId)
        assertInstanceOf((page as ConfigurableEP<*>).createConfigurable(), ToolbeltConfigurable::class.java)
    }

    private fun bean(id: String, displayName: String) = FeatureBean().apply {
        this.id = id
        this.displayName = displayName
    }
}
