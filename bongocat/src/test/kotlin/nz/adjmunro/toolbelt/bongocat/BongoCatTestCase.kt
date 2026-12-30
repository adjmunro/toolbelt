package nz.adjmunro.toolbelt.bongocat

import com.intellij.ide.impl.HeadlessDataManager
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.EditorTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import java.awt.event.KeyEvent
import nz.adjmunro.toolbelt.core.ToolbeltSettings
import nz.adjmunro.toolbelt.core.testing.settleProjectSystem

abstract class BongoCatTestCase : BasePlatformTestCase() {
    internal val cats get() = BongoCats.getInstance()
    internal lateinit var editor: EditorImpl

    /** The time the cat sees. */
    protected var time = 1_000_000L

    override fun setUp() {
        super.setUp()
        settleProjectSystem(project)
        // Without this the test data context has no editor in it, and the listener gets nothing.
        HeadlessDataManager.fallbackToProductionDataManager(testRootDisposable)
        cats.now = { time }
    }

    override fun tearDown() {
        try {
            // Off drops every cat and picture, and on forgets that one broke, so no test inherits them.
            ToolbeltSettings.getInstance().setEnabled(BongoCatFeature.id, false)
            ToolbeltSettings.getInstance().setEnabled(BongoCatFeature.id, true)
            BongoCatSettings.getInstance().loadState(BongoCatSettings.Data())
            cats.now = { System.nanoTime() / 1_000_000 }
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    protected fun open(text: String, width: Int = 800, height: Int = 600) {
        // The fixture's own editor is untyped. The IDE opens files in main editors, and only those get a cat.
        val document = EditorFactory.getInstance().createDocument(text)
        val opened = EditorFactory.getInstance().createEditor(document, project, EditorKind.MAIN_EDITOR) as EditorImpl
        Disposer.register(testRootDisposable) { EditorFactory.getInstance().releaseEditor(opened) }
        editor = opened
        EditorTestUtil.setEditorVisibleSizeInPixels(editor, width, height)
    }

    /** A real key event. `myFixture.type` skips the step that tells listeners about typing. */
    protected fun press(keys: String, target: Editor = editor, gap: Long = 100) {
        for (key in keys) {
            time += gap
            val event = KeyEvent(target.contentComponent, KeyEvent.KEY_TYPED, 0, 0, KeyEvent.VK_UNDEFINED, key)
            assertTrue((target as EditorImpl).processKeyTyped(event))
        }
    }

    /** Moves the clock on and lets the cat notice, as its timer would. */
    protected fun pass(millis: Long) {
        time += millis
        cat()?.catchUp()
    }

    internal fun cat(target: Editor = editor): BongoCat? =
        target.contentComponent.components.filterIsInstance<BongoCat>().also { assertTrue(it.size <= 1) }.firstOrNull()

    internal fun waitForArt(): CatArt {
        PlatformTestUtil.waitWithEventsDispatching("the pictures never loaded", { cats.art != null }, 10)
        return cats.art!!
    }

    protected val lines = (1..200).joinToString("\n") { "line $it of some text that is long enough to scroll sideways a bit" }
}
