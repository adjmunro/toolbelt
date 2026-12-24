package dev.toolbelt.brackets

import com.intellij.openapi.command.WriteCommandAction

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
