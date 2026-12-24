package dev.toolbelt.brackets

import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.testFramework.EditorTestUtil

class RestrainedModeTest : BracketsTestCase() {
    private val code = "class A {\n    fun a() {\n        f(x[1])\n    }\n    fun b() { g() }\n}\nval c = h()"

    override fun setUp() {
        super.setUp()
        change { copy(restrained = true) }
    }

    private fun caretTo(marker: String) =
        myFixture.editor.caretModel.moveToOffset(myFixture.editor.document.text.indexOf(marker))

    private fun openVisibly(text: String, lines: Int = 50) {
        myFixture.configureByText("a.kt", text)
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
        var restarts = 0
        project.messageBus.connect(testRootDisposable).subscribe(
            DaemonCodeAnalyzer.DAEMON_EVENT_TOPIC,
            object : DaemonCodeAnalyzer.DaemonListener {
                override fun daemonCancelEventOccurred(reason: String) {
                    restarts++
                }
            },
        )
        for (marker in listOf("f(x", "1]", "class", "fun b")) caretTo(marker)
        assertEquals(0, restarts)
    }

    fun `test the opacity sets how faded brackets look, from invisible to unchanged`() {
        openVisibly(code)
        caretTo("f(x")
        for ((percent, alpha) in listOf(0 to 0, 40 to 102, 100 to 255)) {
            change { copy(fadedOpacity = percent) }
            val shown = myFixture.editor.markupModel.allHighlighters.filter { it.layer == BracketsService.LAYER + 1 }
            assertNotEmpty(shown)
            assertEquals(setOf(alpha), shown.map { it.getTextAttributes(null)!!.foregroundColor.alpha }.toSet())
        }
    }

    fun `test only brackets near the screen are faded, and scrolling fades more`() {
        openVisibly("fun a() {\n    f(1)\n}\n" + "val x = g()\n".repeat(1000), lines = 20)
        caretTo("f(1")
        val atTop = faded().length
        assertTrue("$atTop", atTop in 10..200)

        val editor = myFixture.editor
        editor.scrollingModel.scrollVertically(editor.visualLineToY(500))
        val offset = editor.calculateVisibleRange().startOffset
        assertTrue(
            editor.markupModel.allHighlighters.any { it.layer == BracketsService.LAYER + 1 && it.startOffset in offset..offset + 100 },
        )
    }

    fun `test switching the mode off removes the fading at once`() {
        openVisibly(code)
        caretTo("f(x")
        assertTrue(faded().isNotEmpty())
        change { copy(restrained = false) }
        assertEquals("", faded())
    }
}
