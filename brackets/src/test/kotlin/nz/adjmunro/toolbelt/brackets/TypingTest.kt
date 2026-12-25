package nz.adjmunro.toolbelt.brackets

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.ex.MarkupModelEx
import com.intellij.openapi.editor.ex.RangeHighlighterEx
import com.intellij.openapi.editor.impl.DocumentMarkupModel
import com.intellij.openapi.editor.impl.event.MarkupModelListener
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressManager
import com.intellij.testFramework.PlatformTestUtil

/** Code is unbalanced for much of the time someone types. Colours elsewhere must hold still. */
class TypingTest : BracketsTestCase() {
    private val before = """
        class A {
            fun a() {
                f(1)
                <caret>
            }

            fun b(x: Int) {
                g { h(2) }
            }
        }

        class B { fun c() {} }
    """.trimIndent()

    /** Types [typed] without the IDE's help, and checks that every bracket after function `a` keeps its colour. */
    private fun assertRestHolds(typed: String, text: String = before) {
        open("a.kt", text)
        val tail = coloured().substringAfter("fun b")
        insert(typed)
        myFixture.doHighlighting()
        assertEquals("after typing $typed", tail, coloured().substringAfter("fun b"))
    }

    private fun insert(typed: String) = WriteCommandAction.runWriteCommandAction(project) {
        myFixture.editor.document.insertString(myFixture.editor.caretModel.offset, typed)
    }

    fun `test an unclosed curly bracket`() = assertRestHolds("if (x) {")

    fun `test an unclosed round bracket`() = assertRestHolds("g(h(1)")

    fun `test an unclosed square bracket`() = assertRestHolds("x[1")

    fun `test an unclosed template`() = assertRestHolds("val s = \"\${x")

    fun `test an extra closing curly bracket on its own line`() = assertRestHolds("}")

    fun `test an extra closing curly bracket after code`() = assertRestHolds("g() }")

    fun `test an extra closing round bracket`() = assertRestHolds("g(1))")

    fun `test an unclosed bracket before the function's own`() = assertRestHolds(
        "{ ", before.replace("<caret>", "").replace("fun a() {", "fun a() {<caret>"),
    )

    fun `test a new function without its closing bracket`() = assertRestHolds("}\n\n    fun n() {\n        f(1)")

    fun `test a deleted closing bracket`() {
        open("a.kt", before)
        val tail = coloured().substringAfter("fun b")
        val document = myFixture.editor.document
        WriteCommandAction.runWriteCommandAction(project) {
            val at = document.text.indexOf("    }\n\n    fun b")
            document.deleteString(at, at + 5)
        }
        myFixture.doHighlighting()
        assertEquals(tail, coloured().substringAfter("fun b"))
    }

    fun `test the odd bracket out has no colour and its neighbours keep theirs`() {
        open("a.kt", "fun a() {\n    f((1)\n}\n\nfun b() {}")
        assertEquals("fun a(1)1 {1\n    f((21)2\n}1\n\nfun b(1)1 {1}1", coloured())
    }

    fun `test badly indented but balanced code is paired by its brackets`() {
        open("a.kt", "class A {\nfun a() {\nf(1)\n        }\n    }")
        assertEquals("class A {1\nfun a(2)2 {2\nf(31)3\n        }2\n    }1", coloured())
    }

    fun `test an unclosed XML tag does not recolour what follows`() {
        open("a.xml", "<a>\n    <caret>\n    <b><c/></b>\n</a>")
        val tail = coloured().substringAfterLast("\n    ")
        insert("<d>")
        myFixture.doHighlighting()
        assertEquals(tail, coloured().substringAfterLast("\n    "))
    }

    fun `test an edit only replaces the highlighters it changes`() {
        open("a.kt", before)
        val old = brackets().toSet()
        insert("f(2)")
        myFixture.doHighlighting()
        val new = brackets().toSet()

        assertTrue("every old bracket keeps its highlighter", new.containsAll(old))
        assertEquals(old.size + 2, new.size)
    }

    fun `test colours and guides survive a deletion undone before the next pass`() {
        open("a.kt", before)
        val expected = coloured() to guideLines()
        deleteAndUndo("        g { h(2) }\n    }\n")
        myFixture.doHighlighting()
        assertEquals(expected, coloured() to guideLines())
    }

    fun `test an opener closed by another kind has no colour`() {
        open("a.kt", "val x = f(1] + g(2)")
        assertEquals("val x = f(1] + g(12)1", coloured())
    }

    fun `test a round bracket does not close over an open curly one`() {
        open("a.kt", "val x = f({ ) })")
        assertEquals("val x = f(1{2 ) }2)1", coloured())
    }

    fun `test an unclosed lambda does not cost the call around it its colour`() {
        open("a.kt", "fun a() {\n    f(\n        run {\n        g(1),\n    )\n}")
        assertEquals("fun a(1)1 {1\n    f(2\n        run {\n        g(31)3,\n    )2\n}1", coloured())
    }

    fun `test a pass interrupted while painting is finished by the next one`() {
        val text = "fun a() {\n" + "    f(1)\n".repeat(2000) + "}"
        myFixture.configureByText("a.kt", text)
        val service = project.service<BracketsService>()
        val file = myFixture.file
        val editor = myFixture.editor
        // Lets the scan through and cancels once some brackets are on screen, as a keystroke might.
        val indicator = EmptyProgressIndicator()
        var added = 0
        val markup = DocumentMarkupModel.forDocument(editor.document, project, true) as MarkupModelEx
        markup.addMarkupModelListener(testRootDisposable, object : MarkupModelListener {
            override fun afterAdded(highlighter: RangeHighlighterEx) {
                if (++added == 1000) indicator.cancel()
            }
        })
        val interrupted = ApplicationManager.getApplication().executeOnPooledThread<Boolean> {
            try {
                ProgressManager.getInstance().runProcess({ runReadActionBlocking { service.update(file, editor) } }, indicator)
                false
            } catch (e: ProcessCanceledException) {
                true
            }
        }
        assertTrue(PlatformTestUtil.waitForFuture(interrupted, 30_000))
        assertTrue("stopped half way", brackets().size in 1..3000)

        myFixture.doHighlighting()
        assertEquals("fun a(1)1 {1\n" + "    f(21)2\n".repeat(2000) + "}1", coloured())
        assertEquals(listOf(0 to 2001), guideLines())
    }

    fun `test pairing hostile input can be interrupted`() {
        // Every closer looks through all the openers, so this takes seconds when left alone.
        val count = 100_000
        val roles = List(count) { Role.ROUND_OPEN } + List(count) { Role.SQUARE_CLOSE }
        val zeros = IntArray(roles.size)
        val indicator = EmptyProgressIndicator()
        val interrupted = ApplicationManager.getApplication().executeOnPooledThread<Boolean> {
            try {
                ProgressManager.getInstance().runProcess({
                    indicator.cancel()
                    BracketRecovery(roles, zeros, zeros, BooleanArray(roles.size)).match()
                }, indicator)
                false
            } catch (e: ProcessCanceledException) {
                true
            }
        }
        assertTrue(PlatformTestUtil.waitForFuture(interrupted, 60_000))
    }

    fun `test undoing a wrap leaves no stray highlighters`() {
        open("a.kt", before)
        val original = coloured()
        insert("{")
        myFixture.doHighlighting()
        WriteCommandAction.runWriteCommandAction(project) {
            val at = myFixture.editor.caretModel.offset
            myFixture.editor.document.deleteString(at, at + 1)
        }
        myFixture.doHighlighting()
        assertEquals(original, coloured())
    }
}
