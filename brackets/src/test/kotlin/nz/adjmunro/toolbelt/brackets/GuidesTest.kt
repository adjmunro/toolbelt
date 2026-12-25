package nz.adjmunro.toolbelt.brackets

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.editor.VisualPosition
import com.intellij.testFramework.EditorTestUtil
import java.awt.Color
import java.awt.image.BufferedImage

/** Which scopes get a guide, which one is active, and where the line is really drawn. */
class GuidesTest : BracketsTestCase() {
    private val nested = "class A {\n    fun a() {\n        run {\n            f(1)\n        }\n    }\n}"

    fun `test one guide per scope over several lines`() {
        open("a.kt", nested)
        assertEquals(listOf(0 to 6, 1 to 5, 2 to 4), guideLines())
        assertEquals(listOf(0, 1, 2), guides().map { depthOf(it.customRenderer as GuideRenderer) })
    }

    fun `test brackets opened on one line share a guide`() {
        open("a.kt", "val x = f(g {\n    h(1)\n})")
        assertEquals(listOf(0 to 2), guideLines())
    }

    fun `test lambdas passed one after another`() {
        open("a.kt", "val x = f({\n    g()\n}, {\n    h()\n})")
        assertEquals(listOf(0 to 2, 2 to 4), guideLines())
    }

    fun `test no guide without a line to draw beside`() {
        open("a.kt", "fun a() { f(1) }\nfun b() {\n}")
        assertEmpty(guides())
    }

    fun `test YAML guides follow indentation`() {
        open("a.yaml", "a:\n  b:\n    c: 1\n\n  # note\n  d: 2\ne: 3")
        assertEquals(listOf(0 to 5, 1 to 2), guideLines())
    }

    fun `test a YAML comment indented less than its block does not end the guide`() {
        open("a.yaml", "a:\n  b: 1\n# note\n  c: 2\nd: 3")
        assertEquals(listOf(0 to 3), guideLines())
    }

    fun `test the caret picks the innermost guide`() {
        open("a.kt", nested)
        val text = myFixture.editor.document.text
        fun at(marker: String): Pair<Int, Int>? {
            myFixture.editor.caretModel.moveToOffset(text.indexOf(marker))
            return activeGuideLines()
        }
        assertEquals("on one-line brackets, the scope around them", 2 to 4, at("1)"))
        assertEquals("in a header, the scope around it", 0 to 6, at("fun a"))
        assertEquals("before the closing bracket", 1 to 5, at("    }\n}"))
        assertNull(at("class"))
    }

    fun `test only the active guide shows with passive ones off`() {
        change { copy(passiveGuides = false) }
        open("a.kt", nested)
        caretTo("f(1)")
        assertEquals(emptyList<Int>(), drawnLines(0))
        assertEquals(emptyList<Int>(), drawnLines(4))
        assertEquals(listOf(3), drawnLines(8))
    }

    fun `test every guide is passive with the active one off`() {
        change { copy(activeGuide = false) }
        open("a.kt", nested)
        caretTo("f(1)")
        assertNull(activeGuideLines())
        assertEquals(listOf(1, 2, 3, 4, 5), drawnLines(0))
        assertEquals(strengthAt(4, line = 3), strengthAt(8, line = 3))
    }

    fun `test the active guide is wider and more opaque than a passive one`() {
        open("a.kt", nested)
        caretTo("f(1)")
        val (activeWidth, activeAlpha) = strengthAt(8, line = 3)
        val (passiveWidth, passiveAlpha) = strengthAt(4, line = 3)
        assertTrue("$activeWidth > $passiveWidth", activeWidth > passiveWidth)
        assertTrue("$activeAlpha > $passiveAlpha", activeAlpha > passiveAlpha)
    }

    fun `test a guide passes blank lines and stops at text in its way`() {
        val quotes = "\"\"\""
        open("a.kt", "class A {\n    val a = f(\n        $quotes\n      in\n\n    at\nout\n        $quotes,\n    )\n}")
        assertEquals(listOf(2, 3, 4, 7), drawnLines(4))
        assertEquals(listOf(1, 2, 3, 4, 5, 7, 8), drawnLines(0))
    }

    fun `test a guide does not wait for the next scan to give way to typed text`() {
        open("a.kt", "class A {\n    f(\n        1,\n        2,\n    )\n}")
        assertEquals(listOf(2, 3), drawnLines(4))
        WriteCommandAction.runWriteCommandAction(project) {
            val document = myFixture.editor.document
            document.deleteString(document.getLineStartOffset(3), document.getLineStartOffset(3) + 8)
        }
        assertEquals(listOf(2), drawnLines(4))
    }

    fun `test tabs count as columns`() {
        open("a.kt", "class A {\n\tfun a() {\n        f(1)\n\t\tf(2)\n\t}\n}")
        assertEquals(listOf(2, 3), drawnLines(4))
    }

    fun `test a folded scope has no guide and lines after it keep theirs`() {
        open("a.kt", "class A {\n    fun a() {\n        f(1)\n    }\n    val b = 1\n}")
        val editor = myFixture.editor
        val start = editor.document.text.indexOf("{\n        f")
        val end = editor.document.text.indexOf("}\n    val") + 1
        editor.foldingModel.runBatchFoldingOperation {
            val region = editor.foldingModel.allFoldRegions.find { it.startOffset == start }
                ?: editor.foldingModel.addFoldRegion(start, end, "...")!!
            region.isExpanded = false
        }
        assertEquals(emptyList<Int>(), drawnLines(4))
        assertEquals("visual lines", listOf(1, 2), drawnLines(0))
    }

    fun `test a guide passes soft-wrapped code but not text wrapped to the left of it`() {
        val quotes = "\"\"\""
        val long = "aaaaaaaaaaaaaaaa bbbbbbbbbbbbbbbbbbb ccccccccccccccc ddddddddddddddddddd"
        open("a.kt", "class A {\n    fun a() {\n        f(\"$long\")\n        f($quotes\n$long\n$quotes)\n        f(1)\n    }\n}")
        val editor = myFixture.editor
        assertTrue(EditorTestUtil.configureSoftWraps(editor, 40))
        val text = editor.document.text
        fun visualLine(offset: Int) = editor.offsetToVisualLine(offset, false)
        val code = visualLine(text.indexOf("ccc"))
        val string = visualLine(text.lastIndexOf("ccc"))
        assertTrue("both wrap", code > 2 && string > visualLine(text.lastIndexOf("aaaaaaaaaaaaaaaa")))

        val header = visualLine(text.indexOf("f($quotes"))
        assertEquals((2..header) + visualLine(text.indexOf("f(1)")), drawnLines(4))
    }

    fun `test a diff viewer on the same document draws none of ours`() {
        open("a.kt", nested)
        val factory = EditorFactory.getInstance()
        val diff = factory.createEditor(myFixture.editor.document, project, EditorKind.DIFF)
        try {
            assertNotEmpty(drawnLines(0))
            assertEquals(emptyList<Int>(), drawnLines(0, diff))
        } finally {
            factory.releaseEditor(diff)
        }
    }

    private fun caretTo(marker: String) =
        myFixture.editor.caretModel.moveToOffset(myFixture.editor.document.text.indexOf(marker))

    private fun depthOf(renderer: GuideRenderer): Int = (0 until BracketColors.COUNT).single { GuideRenderer.of(it) === renderer }

    /** Paints our guides alone and returns the visual lines that have one at [column]. */
    private fun drawnLines(column: Int, editor: Editor = myFixture.editor): List<Int> {
        val image = paintGuides(editor)
        val x = editor.visualPositionToXY(VisualPosition(0, column)).x
        return (0..lastLine(editor)).filter { alpha(image, x, middleOf(editor, it)) > 0 }
    }

    /** Width in pixels and alpha of the guide at [column]. */
    private fun strengthAt(column: Int, line: Int): Pair<Int, Int> {
        val editor = myFixture.editor
        val image = paintGuides(editor)
        val x = editor.visualPositionToXY(VisualPosition(0, column)).x
        val y = middleOf(editor, line)
        return generateSequence(x) { it + 1 }.takeWhile { alpha(image, it, y) > 0 }.count() to alpha(image, x, y)
    }

    private fun lastLine(editor: Editor): Int = editor.offsetToVisualLine(editor.document.textLength, false)

    private fun middleOf(editor: Editor, line: Int): Int = editor.visualLineToYRange(line).let { (it[0] + it[1]) / 2 }

    private fun alpha(image: BufferedImage, x: Int, y: Int): Int = Color(image.getRGB(x, y), true).alpha

    private fun paintGuides(editor: Editor): BufferedImage {
        val image = BufferedImage(800, editor.visualLineToYRange(lastLine(editor))[1], BufferedImage.TYPE_INT_ARGB)
        val g = image.createGraphics()
        g.clipRect(0, 0, image.width, image.height)
        for (guide in guides()) guide.customRenderer!!.paint(editor, guide, g)
        g.dispose()
        return image
    }
}
