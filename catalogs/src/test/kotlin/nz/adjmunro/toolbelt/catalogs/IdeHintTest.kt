package nz.adjmunro.toolbelt.catalogs

import com.intellij.codeInsight.hints.declarative.DeclarativeInlayHintsSettings
import com.intellij.codeInsight.hints.declarative.InlayHintsProviderExtensionBean
import com.intellij.configurationStore.serialize
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.components.service
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.util.xmlb.XmlSerializer
import nz.adjmunro.toolbelt.core.ToolbeltSettings

/** The IDE's own hint must be back as the user had it whenever ours is off. */
class IdeHintTest : CatalogTestCase() {
    private val hints get() = DeclarativeInlayHintsSettings.getInstance()
    private val bean get() = InlayHintsProviderExtensionBean.EP.extensionList.single { it.providerId == IdeHint.IDE_PROVIDER }

    private var stored: Boolean?
        get() = hints.isProviderEnabled(IdeHint.IDE_PROVIDER)
        set(value) = store(IdeHint.IDE_PROVIDER, value)

    /** What the IDE shows and the settings page has ticked. */
    private val isShown get() = stored ?: bean.isEnabledByDefault

    private fun store(provider: String, value: Boolean?): Unit = runWriteAction {
        if (value == null) hints.state.providerIdToEnabled.remove(provider) else hints.setProviderEnabled(provider, value)
        Unit
    }

    override fun setUp() {
        super.setUp()
        ours(false)
        stored = null
    }

    override fun tearDown() {
        try {
            store(IdeHint.OUR_PROVIDER, null)
            ours(false)
            stored = null
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    private fun ours(isOn: Boolean) {
        settings.change { it.copy(scriptHints = isOn) }
        settle()
    }

    /** A highlighting pass, and what it leads to. */
    private fun settle() {
        service<IdeHint>().update()
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    }

    /** Apply on the Inlay Hints page writes every box as it is, whether the user touched it or not. */
    private fun applyOnHintsPage() {
        stored = isShown
        settle()
    }

    fun `test our hint replaces the IDE's, and gives way again`() {
        assertTrue(isShown)
        ours(true)
        assertFalse(isShown)
        assertNull("the user's settings are left alone", stored)
        ours(false)
        assertTrue(isShown)
    }

    fun `test a highlighting pass is enough to replace it`() {
        settings.change { it.copy(scriptHints = true) }
        bean.isEnabledByDefault = true
        catalog("[libraries]\nokhttp = \"a:okhttp:1.0\"")
        myFixture.configureByText("build.gradle.kts", "libs.okhttp")
        myFixture.doHighlighting()
        assertFalse(isShown)
    }

    fun `test Apply on the hints page doesn't turn it off for good`() {
        ours(true)
        applyOnHintsPage()
        assertNull(stored)
        applyOnHintsPage()
        ours(false)
        assertTrue(isShown)
        assertNull(stored)
    }

    fun `test Apply right before ours goes off`() {
        ours(true)
        stored = false
        ours(false)
        assertTrue(isShown)
    }

    fun `test the whole feature off`() {
        ours(true)
        stored = false
        try {
            ToolbeltSettings.getInstance().setEnabled("catalogs", false)
            settle()
            assertTrue(isShown)
        } finally {
            ToolbeltSettings.getInstance().setEnabled("catalogs", true)
        }
        settle()
        assertFalse(isShown)
    }

    fun `test our hint unticked on the hints page`() {
        ours(true)
        // One Apply stores both.
        store(IdeHint.OUR_PROVIDER, false)
        applyOnHintsPage()
        assertTrue(isShown)
    }

    fun `test the user's own choices are kept`() {
        stored = false
        ours(true)
        ours(false)
        assertEquals("off from before", false, stored)

        stored = true
        ours(true)
        assertTrue("on from before", isShown)
        applyOnHintsPage()
        ours(false)
        assertEquals(true, stored)

        ours(true)
        stored = false
        settle()
        ours(false)
        assertEquals("turned off after having been on", false, stored)
    }

    fun `test the plugin unloads`() {
        ours(true)
        stored = false
        service<IdeHint>().dispose()
        assertTrue(isShown)
        assertNull(stored)
    }

    fun `test the IDE closes right after Apply`() {
        ours(true)
        stored = false
        IdeHintCloser().appClosing()
        assertNull("what gets saved is as the user had it", stored)
        // Should the plugin still be there after a restart, it goes on as before.
        settle()
        applyOnHintsPage()
        ours(false)
        assertTrue(isShown)
    }

    fun `test what it remembers survives a restart`() {
        val before = IdeHint.Data(isOffBecauseOfUs = true)
        val element = serialize(before)!!
        assertEquals(before, XmlSerializer.deserialize(element, IdeHint.Data::class.java))
    }
}
