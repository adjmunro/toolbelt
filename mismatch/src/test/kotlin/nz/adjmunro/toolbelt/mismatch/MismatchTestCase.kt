package nz.adjmunro.toolbelt.mismatch

import com.intellij.openapi.editor.Editor
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import nz.adjmunro.toolbelt.core.ToolbeltSettings
import nz.adjmunro.toolbelt.core.testing.JvmProjectDescriptor
import nz.adjmunro.toolbelt.core.testing.settleProjectSystem

/** Runs the IDE's real highlighting passes and reads the hints back out of the editor. */
abstract class MismatchTestCase : BasePlatformTestCase() {
    override fun getProjectDescriptor() = JvmProjectDescriptor

    // The Analysis API refuses to run on the EDT, so the test body runs off it.
    override fun runInDispatchThread() = false

    override fun setUp() {
        super.setUp()
        settleProjectSystem(project)
    }

    override fun tearDown() {
        try {
            MismatchSettings.getInstance().loadState(MismatchSettings.Data())
            ToolbeltSettings.getInstance().loadState(ToolbeltSettings.Data())
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    /**
     * [code] with the expected hints written in place, each after [MARK] at the end of its line. A line without
     * one must not have a hint.
     */
    protected fun check(code: String, fileName: String = "a.kt") {
        val expected = code.trimIndent()
        open(expected.lines().joinToString("\n") { it.substringBefore(MARK).trimEnd() }, fileName)
        assertEquals(expected, annotated())
    }

    protected fun open(code: String, fileName: String = "a.kt") {
        myFixture.configureByText(fileName, code)
        highlight()
    }

    protected fun highlight() {
        myFixture.doHighlighting()
    }

    /** The editor's text with the hints it shows written in place. */
    protected fun annotated(editor: Editor = myFixture.editor): String = runInEdtAndGet {
        val document = editor.document
        val byLine = MismatchInlays.inlays(editor).groupBy({ document.getLineNumber(it.offset) }, { it.renderer.text })
        document.text.lines()
            .mapIndexed { line, text -> (listOf(text) + byLine[line].orEmpty()).joinToString(MARK) }
            .joinToString("\n")
    }

    protected fun hints(): List<String> = runInEdtAndGet { MismatchInlays.inlays(myFixture.editor).map { it.renderer.text } }

    protected fun tooltip(): String = runInEdtAndGet { MismatchInlays.inlays(myFixture.editor).single().renderer.hint.tooltip }

    protected fun settings(change: MismatchSettings.Data.() -> MismatchSettings.Data) = runInEdtAndWait {
        val settings = MismatchSettings.getInstance()
        settings.update(settings.state.change())
    }

    companion object {
        const val MARK = " ⟹ "
    }
}
