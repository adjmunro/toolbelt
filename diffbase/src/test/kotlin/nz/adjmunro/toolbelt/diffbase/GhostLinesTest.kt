package nz.adjmunro.toolbelt.diffbase

import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.LogicalPosition
import com.intellij.openapi.editor.VisualPosition
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.testFramework.EditorTestUtil

/** Old lines take room on screen and nothing else. */
class GhostLinesTest : GitTestCase() {
    private fun ghosts(editor: Editor): List<Inlay<out GhostRenderer>> =
        editor.inlayModel.getBlockElementsInRange(0, editor.document.textLength, GhostRenderer::class.java)

    private fun open(base: String, current: String): Editor {
        repo.commit("a", "a.txt", base)
        repo.write("a.txt", current)
        register()
        pick(Base.Uncommitted)
        return open("a.txt").also { EditorTestUtil.setEditorVisibleSize(it, 40, 20) }
    }

    fun `test the caret, selection and positions pass over them`() {
        val editor = open("a\nold 1\nold 2\nb\nc\n", "a\nb\nc\n")
        val ghost = ghosts(editor).single()
        assertEquals(2 * editor.lineHeight, ghost.heightInPixels)
        assertEquals(1, editor.document.getLineNumber(ghost.offset))

        editor.caretModel.moveToOffset(0)
        EditorTestUtil.executeAction(editor, IdeActions.ACTION_EDITOR_MOVE_CARET_DOWN)
        assertEquals(LogicalPosition(1, 0), editor.caretModel.logicalPosition)
        EditorTestUtil.executeAction(editor, IdeActions.ACTION_EDITOR_MOVE_CARET_RIGHT)
        assertEquals(3, editor.caretModel.offset)
        assertEquals(VisualPosition(1, 1), editor.caretModel.visualPosition)
        EditorTestUtil.executeAction(editor, IdeActions.ACTION_SELECT_ALL)
        assertEquals("a\nb\nc\n", editor.selectionModel.selectedText)
    }

    fun `test old lines inside a collapsed region are hidden and come back`() {
        val editor = open("a\nb\nold\nc\nd\n", "a\nb\nc\nd\n")
        val before = editor.contentComponent.preferredSize.height
        val region = EditorTestUtil.addFoldRegion(editor, 0, 7, "...", true)
        assertEquals(-1, ghosts(editor).single().bounds?.y ?: -1)
        editor.foldingModel.runBatchFoldingOperation { region.isExpanded = true }
        assertNotNull(ghosts(editor).single().bounds)
        assertEquals(before, editor.contentComponent.preferredSize.height)
    }

    fun `test long old lines wrap with the editor`() {
        val editor = open("a\n${"word ".repeat(40)}\nb\n", "a\nb\n")
        assertEquals(editor.lineHeight, ghosts(editor).single().heightInPixels)
        EditorTestUtil.configureSoftWraps(editor, 40)
        assertTrue(ghosts(editor).single().heightInPixels >= 3 * editor.lineHeight)
    }

    fun `test lines deleted from the end sit below the last line`() {
        val editor = open("a\nb", "a")
        val ghost = ghosts(editor).single()
        assertEquals("b", ghost.renderer.lines.last().line.text)
        assertEquals(Inlay.Placement.BELOW_LINE, ghost.placement)
    }

    fun `test an emptied file shows all of the old one`() {
        val editor = open("a\nb\n", "")
        assertEquals(listOf("a", "b"), ghosts(editor).single().renderer.lines.map { it.line.text })
    }

    fun `test an enormous old line is cut short`() {
        val editor = open("a\n${"x".repeat(100_000)}\nb\n", "a\nb\n")
        assertTrue(ghosts(editor).single().renderer.lines.single().line.text.length < 3000)
    }

    fun `test the setting hides them and keeps the rest`() {
        val editor = open("a\nold\nb\n", "a\nnew\nb\n")
        assertSize(1, ghosts(editor))
        DiffBaseSettings.getInstance().update(DiffBaseSettings.Data(ghostLines = false))
        settle()
        assertEmpty(ghosts(editor))
        assertSize(1, service.differences(editor))
        DiffBaseSettings.getInstance().update(DiffBaseSettings.Data())
        settle()
        assertSize(1, ghosts(editor))
    }

    fun `test the settings for words and for the scrollbar each hide only their part`() {
        val editor = open("a\nval old = 1\nb\ngone\nc\n", "a\nval new = 1\nb\nc\n") as EditorEx
        fun update(data: DiffBaseSettings.Data) {
            DiffBaseSettings.getInstance().update(data)
            settle()
        }
        val word = DiffColors.attributes(editor.colorsScheme, DiffColors.CHANGED_WORD).backgroundColor
        fun backgrounds() = editor.markupModel.allHighlighters.mapNotNull { it.getTextAttributes(editor.colorsScheme)?.backgroundColor }
        fun marks() = editor.markupModel.allHighlighters.count { it.getErrorStripeMarkColor(editor.colorsScheme) != null }
        val all = backgrounds()
        assertSize(1, all.filter { it == word })
        // The changed line, and the place of the deleted one.
        assertEquals(2, marks())

        update(DiffBaseSettings.Data(wordHighlights = false))
        assertEquals(all - word, backgrounds())
        assertEquals(2, marks())
        assertTrue(ghosts(editor).none { it.renderer.showWords })
        update(DiffBaseSettings.Data(scrollbarMarks = false))
        assertSameElements(backgrounds(), all)
        assertEquals(0, marks())
        assertTrue(ghosts(editor).all { it.renderer.showWords })
        update(DiffBaseSettings.Data())
        assertSameElements(backgrounds(), all)
        assertEquals(2, marks())
    }

    fun `test typing elsewhere keeps the same blocks`() {
        val editor = open("a\nold\nb\nc\n", "a\nb\nc\n")
        val before = ghosts(editor).single()
        edit(editor.document) { insertString(textLength, "x") }
        assertSame(before, ghosts(editor).single())
    }
}
