package nz.adjmunro.toolbelt.verticalmap

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.editor.ex.util.EditorUtil
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.testFramework.fixtures.DefaultLightProjectDescriptor
import kotlinx.coroutines.Job
import nz.adjmunro.toolbelt.core.FeatureBean
import nz.adjmunro.toolbelt.core.ToolbeltSettings
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.util.concurrent.CompletableFuture

class CopyVerticalMapActionTest : BasePlatformTestCase() {
    private val action = "nz.adjmunro.toolbelt.verticalmap.CopyAsText"

    override fun getProjectDescriptor(): DefaultLightProjectDescriptor = SampleProjectDescriptor

    override fun tearDown() {
        try {
            ToolbeltSettings.getInstance().loadState(ToolbeltSettings.Data())
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    private fun clipboard() = CopyPasteManager.getInstance().getContents<String>(DataFlavor.stringFlavor)

    fun `test copies the map of the function at the caret`() {
        myFixture.configureByText("Desk.kt", "package app\nclass Desk { fun open() = greet(); fun greet() { <caret> } }")
        CopyPasteManager.getInstance().setContents(StringSelection("before"))

        assertTrue(myFixture.testAction(ActionManager.getInstance().getAction(action)).isEnabledAndVisible)
        PlatformTestUtil.waitWithEventsDispatching("Nothing was copied", { clipboard() != "before" }, 60)

        assertEquals("start: app.Desk.greet\n\nboxes\nmiddle  app.Desk : greet, open", clipboard()?.trim())
    }

    fun `test leaves the clipboard alone if the caret is in nothing`() {
        myFixture.configureByText("Desk.kt", "package <caret>app\nclass Desk")
        CopyPasteManager.getInstance().setContents(StringSelection("before"))

        PlatformTestUtil.waitForFuture(project.getService(MapCopier::class.java).copy(myFixture.editor, myFixture.file.virtualFile, myFixture.caretOffset).asFuture(), 60_000)

        assertEquals("before", clipboard())
    }

    fun `test is only there for Kotlin files, and while the feature is on`() {
        myFixture.configureByText("notes.txt", "Desk")
        assertFalse(isShown())
        myFixture.configureByText("Desk.kt", "class Desk")
        assertTrue(isShown())
        ToolbeltSettings.getInstance().setEnabled(VerticalMapFeature.id, false)
        assertFalse(isShown())
        ToolbeltSettings.getInstance().setEnabled(VerticalMapFeature.id, true)
        assertTrue(isShown())
    }

    fun `test the feature is registered and on by default`() {
        assertTrue(FeatureBean.EP_NAME.extensionList.any { it.id == VerticalMapFeature.id })
        assertTrue(VerticalMapFeature.isEnabled)
    }

    /** Without running it. */
    private fun isShown(): Boolean {
        val event = TestActionEvent.createTestEvent(ActionManager.getInstance().getAction(action), EditorUtil.getEditorDataContext(myFixture.editor))
        ActionManager.getInstance().getAction(action).update(event)
        return event.presentation.isEnabledAndVisible
    }

    private fun Job.asFuture() = CompletableFuture<Unit>().also { future -> invokeOnCompletion { future.complete(Unit) } }
}
