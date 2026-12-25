package nz.adjmunro.toolbelt.brackets

import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.codeInsight.daemon.impl.DaemonCodeAnalyzerImpl
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.EditorTestUtil
import com.intellij.ui.ColorUtil
import java.awt.Color

class RestrainedModeTest : BracketsTestCase() {
    private val code = "class A {\n    fun a() {\n        f(x[1])\n    }\n    fun b() { g() }\n}\nval c = h()"

    override fun setUp() {
        super.setUp()
        change { copy(restrained = true) }
    }

    private fun caretTo(marker: String) =
        myFixture.editor.caretModel.moveToOffset(myFixture.editor.document.text.indexOf(marker))

    private fun openVisibly(text: String, lines: Int = 50, name: String = "a.kt") {
        myFixture.configureByText(name, text)
        EditorTestUtil.setEditorVisibleSize(myFixture.editor, 100, lines)
        myFixture.doHighlighting()
    }

    fun `test it is off by default`() = assertFalse(BracketsSettings.Data().restrained)

    fun `test brackets outside the caret's scope fade as the caret moves`() {
        openVisibly(code)
        caretTo("class")
        assertEquals("no scope around the caret, nothing fades", "", faded())
        caretTo("val c")
        assertEquals("", faded())
        caretTo("fun a")
        assertEquals("()", faded())
        caretTo("f(x")
        assertEquals("{()(){()}}()", faded())
        caretTo("1]")
        assertEquals("{(){()}(){()}}()", faded())
    }

    fun `test moving the caret does not restart the daemon`() {
        openVisibly(code)
        val daemon = DaemonCodeAnalyzer.getInstance(project) as DaemonCodeAnalyzerImpl
        // A restart marks the file as not analysed. Its events only fire if the daemon happens to be running.
        assertTrue(daemon.isAllAnalysisFinished(myFixture.file))
        for (marker in listOf("f(x", "1]", "class", "fun b")) caretTo(marker)
        assertTrue(daemon.isAllAnalysisFinished(myFixture.file))

        daemon.restart("the check above can fail")
        assertFalse(daemon.isAllAnalysisFinished(myFixture.file))
    }

    fun `test the opacity sets how faded brackets look, from invisible to unchanged`() {
        openVisibly(code)
        caretTo("f(x")
        for ((percent, alpha) in listOf(0 to 0, 40 to 102, 100 to 255)) {
            change { copy(fadedOpacity = percent) }
            assertEquals(setOf(alpha), fadeColours().map { it.alpha }.toSet())
        }
    }

    fun `test a new opacity reaches an editor whose text is ahead of the last pass`() {
        openVisibly(code)
        caretTo("f(x")
        WriteCommandAction.runWriteCommandAction(project) { myFixture.editor.document.insertString(code.length, "\n") }
        PsiDocumentManager.getInstance(project).commitAllDocuments()
        change { copy(fadedOpacity = 100) }
        myFixture.doHighlighting()
        assertEquals(setOf(255), fadeColours().map { it.alpha }.toSet())
    }

    fun `test a new colour scheme recolours faded brackets, with or without an edit since the last pass`() {
        openVisibly(code)
        caretTo("f(x")
        for (edited in listOf(false, true)) {
            for (name in listOf("Default", "Darcula")) {
                if (edited) {
                    WriteCommandAction.runWriteCommandAction(project) { myFixture.editor.document.insertString(0, "\n") }
                    PsiDocumentManager.getInstance(project).commitAllDocuments()
                }
                val scheme = EditorColorsManager.getInstance().getScheme(name)!!
                (myFixture.editor as EditorEx).colorsScheme = scheme
                ApplicationManager.getApplication().messageBus.syncPublisher(EditorColorsManager.TOPIC).globalSchemeChange(scheme)
                if (edited) myFixture.doHighlighting()
                val expected = (0..2).map { ColorUtil.toHex(BracketColors.color(scheme, it)) }.toSet()
                assertEquals("$name, edited=$edited", expected, fadeColours().map { ColorUtil.toHex(it) }.toSet())
            }
        }
    }

    fun `test one huge line only fades what is on screen, and scrolling along it fades more`() {
        val json = "{" + (0 until 3000).joinToString(",") { "\"k$it\":{\"a\":[1,{\"b\":[2]}]}" } + "}"
        openVisibly(json, name = "a.json")
        caretTo("[2]")
        assertTrue("${fades().size}", fades().size in 10..500)

        val target = json.indexOf("\"k2000\"")
        val editor = myFixture.editor
        editor.scrollingModel.scrollHorizontally(editor.offsetToXY(target).x)
        assertTrue(fades().any { it.startOffset in target..target + 50 })
        assertTrue("${fades().size}", fades().size in 10..500)
    }

    private fun fadeColours(): List<Color> = fades().map { it.getTextAttributes(null)!!.foregroundColor }.also { assertNotEmpty(it) }

    fun `test only brackets near the screen are faded, and scrolling fades more`() {
        openVisibly("fun a() {\n    f(1)\n}\n" + "val x = g()\n".repeat(1000), lines = 20)
        caretTo("f(1")
        val atTop = faded().length
        assertTrue("$atTop", atTop in 10..200)

        val editor = myFixture.editor
        editor.scrollingModel.scrollVertically(editor.visualLineToY(500))
        val offset = editor.calculateVisibleRange().startOffset
        assertTrue(
            fades().any { it.startOffset in offset..offset + 100 },
        )
    }

    fun `test switching the mode off removes the fading at once and for good`() {
        openVisibly(code)
        caretTo("f(x")
        assertTrue(faded().isNotEmpty())
        change { copy(restrained = false) }
        assertEquals("", faded())
        caretTo("1]")
        assertEquals("a caret move before the next pass does not bring it back", "", faded())
    }
}
