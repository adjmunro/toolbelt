package dev.toolbelt.blame

import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.testFramework.EditorTestUtil
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import java.awt.datatransfer.DataFlavor
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** The text at the end of the caret's line, and how it lives with editing. */
class InlineBlameTest : GitBlameTestCase() {
    private val ada = "Ada, 3 weeks ago · Add the file"

    fun `test the caret line shows its author, date and message`() {
        write("a.txt", "one\ntwo\n")
        commit("Add the file\n\nThe body is not shown", author = "Ada", daysAgo = 21)
        write("a.txt", "one\ntwo changed\n")
        commit("Change two", author = "Grace", daysAgo = 3)
        openProject()

        val editor = open("a.txt")
        waitForBlame(editor, ada)
        assertEquals(ada, statusText())

        editor.moveTo(1)
        waitForBlame(editor, "Grace, 3 days ago · Change two")
        assertEquals("Grace, 3 days ago · Change two", statusText())
        assertEquals("one Git run covers the whole file", 1, blameRuns())
    }

    fun `test the empty line after the last line break has no blame`() {
        write("a.txt", "one\ntwo\n")
        commit("Add the file", daysAgo = 21)
        openProject()

        val editor = open("a.txt")
        waitForBlame(editor, ada)
        editor.moveTo(2)
        waitForBlame(editor, null)
        letEverythingSettle()
        assertNull(editor.inlineBlame())
        assertNull(statusText())
    }

    fun `test edits move the blame with the code without running git again`() {
        write("a.txt", "one\ntwo\nthree\nfour\n")
        commit("Add the file", daysAgo = 21)
        write("a.txt", "one\ntwo\nTHREE\nfour\n")
        commit("Shout three", author = "Grace", daysAgo = 3)
        openProject()
        val grace = "Grace, 3 days ago · Shout three"
        val editor = open("a.txt", line = 2)
        waitForBlame(editor, grace)

        // Above: the committed line is now at index 4.
        editor.type(0, "new\nnewer\n")
        editor.moveTo(4)
        waitForBlame(editor, grace)
        editor.moveTo(0)
        waitForBlame(editor, "Uncommitted")
        editor.moveTo(2)
        waitForBlame(editor, ada)

        // Below.
        runInEdtAndGet { editor.document.textLength }.let { editor.type(it, "last") }
        editor.moveTo(4)
        waitForBlame(editor, grace)
        editor.moveTo(6)
        waitForBlame(editor, "Uncommitted")

        // On the line, one key at a time.
        editor.moveTo(4)
        waitForBlame(editor, grace)
        val end = runInEdtAndGet { editor.document.getLineEndOffset(4) }
        " edited".forEachIndexed { i, char -> editor.type(end + i, char.toString()) }
        waitForBlame(editor, "Uncommitted")
        assertEquals("Uncommitted", statusText())

        // And saved, but still not committed.
        save()
        syncWithDisk()
        letEverythingSettle()
        assertEquals("Uncommitted", editor.inlineBlame())
        editor.moveTo(5)
        waitForBlame(editor, ada)

        assertEquals("typing must not run git blame", 1, blameRuns())
    }

    fun `test changes made before the file was opened count as uncommitted`() {
        write("a.txt", "one\ntwo\nthree\n")
        commit("Add the file", daysAgo = 21)
        write("a.txt", "zero\none\nTWO\nthree\n")
        openProject()

        val editor = open("a.txt")
        waitForBlame(editor, "Uncommitted")
        editor.moveTo(1)
        waitForBlame(editor, ada)
        editor.moveTo(2)
        waitForBlame(editor, "Uncommitted")
        editor.moveTo(3)
        waitForBlame(editor, ada)
    }

    fun `test undoing an edit brings the commit back`() {
        write("a.txt", "one\ntwo\n")
        commit("Add the file", daysAgo = 21)
        openProject()
        val editor = open("a.txt")
        waitForBlame(editor, ada)

        editor.type(0, "x")
        waitForBlame(editor, "Uncommitted")
        editor.edit { it.deleteCharAt(0) }
        waitForBlame(editor, ada)
    }

    fun `test pressing Enter leaves no blame text behind on either line`() {
        write("a.txt", "one\ntwo\n")
        commit("Add the file", daysAgo = 21)
        openProject()
        val editor = open("a.txt")
        waitForBlame(editor, ada)

        runInEdtAndWait {
            editor.caretModel.moveToOffset(3)
            EditorTestUtil.executeAction(editor, IdeActions.ACTION_EDITOR_ENTER)
        }

        waitForBlame(editor, "Uncommitted")
        assertEquals(1, runInEdtAndGet { editor.document.getLineNumber(editor.blameInlays().single().offset) })
    }

    fun `test the text does not get in the way of the caret, the selection or copying`() {
        write("a.txt", "one\ntwo\n")
        commit("Add the file", daysAgo = 21)
        openProject()
        val editor = open("a.txt")
        waitForBlame(editor, ada)

        runInEdtAndWait {
            EditorTestUtil.executeAction(editor, IdeActions.ACTION_EDITOR_MOVE_LINE_END)
            assertEquals(3, editor.caretModel.offset)
            assertEquals(3, editor.caretModel.visualPosition.column)
            EditorTestUtil.executeAction(editor, IdeActions.ACTION_EDITOR_MOVE_CARET_RIGHT)
            assertEquals("one key press reaches the next line", 4, editor.caretModel.offset)
            EditorTestUtil.executeAction(editor, IdeActions.ACTION_EDITOR_MOVE_CARET_LEFT)
            assertEquals(3, editor.caretModel.offset)

            EditorTestUtil.executeAction(editor, IdeActions.ACTION_SELECT_ALL)
            assertEquals("one\ntwo\n", editor.selectionModel.selectedText)
            EditorTestUtil.executeAction(editor, IdeActions.ACTION_COPY)
            assertEquals("one\ntwo\n", CopyPasteManager.getInstance().getContents(DataFlavor.stringFlavor))
        }
    }

    fun `test a long text does not add a visual line when soft wraps are on`() {
        val code = "word ".repeat(12).trim()
        write("a.txt", "$code\n$code\n")
        commit("A message that is much too long to fit next to the code", daysAgo = 21)
        openProject()
        val editor = open("a.txt", line = 1)
        waitForBlame(editor, "Ada, 3 weeks ago · A message that is much too long to fit next to the code")

        fun visualLines() = runInEdtAndGet { (editor as EditorEx).offsetToVisualPosition(editor.document.textLength).line }
        runInEdtAndWait {
            // Room for all of the code, and only a few characters of the blame.
            assertTrue(EditorTestUtil.configureSoftWraps(editor, code.length + 8))
        }
        editor.moveTo(0)
        waitForBlame(editor, "Ada, 3 weeks ago · A message that is much too long to fit next to the code")
        val withBlame = visualLines()
        BlameSettings.getInstance().change { it.copy(inline = false) }
        waitForBlame(editor, null)

        assertEquals(visualLines(), withBlame)
    }

    fun `test switching files moves the blame to the new editor`() {
        write("a.txt", "one\n")
        write("b.txt", "one\n")
        commit("Add the file", daysAgo = 21)
        openProject()
        val a = open("a.txt")
        waitForBlame(a, ada)

        val b = open("b.txt")
        waitForBlame(b, ada)
        assertNull(a.inlineBlame())

        open("a.txt")
        waitForBlame(a, ada)
        assertNull(b.inlineBlame())
        assertEquals("going back uses the cache", 2, blameRuns())
    }

    fun `test a slow git runs once per file, off the EDT, however much the caret moves`() {
        write("a.txt", "one\ntwo\nthree\n")
        commit("Add the file", daysAgo = 21)
        openProject()
        slowGitBlameDown()
        val editor = open("a.txt")

        waitFor("git blame started", 1) { blameRuns() }
        val start = System.nanoTime()
        repeat(5) {
            editor.moveTo(it % 3)
            Thread.sleep(150)
        }
        assertTrue("the EDT was blocked", System.nanoTime() - start < 1_500_000_000)
        assertNull("git is still busy", editor.inlineBlame())

        waitForBlame(editor, ada)
        assertEquals(1, blameRuns())
    }

    fun `test leaving a file and coming back while git is busy still ends with its blame`() {
        val names = listOf("a.txt", "b.txt", "c.txt", "d.txt")
        names.forEach { write(it, "one\n") }
        commit("Add the file", daysAgo = 21)
        openProject()
        slowGitBlameDown()

        // Two run at once. The third has to wait its turn, and so does the fourth.
        open("a.txt")
        waitFor("git blame runs", 1) { blameRuns() }
        open("b.txt")
        waitFor("git blame runs", 2) { blameRuns() }
        open("c.txt")
        Thread.sleep(300)
        open("d.txt")
        Thread.sleep(300)
        val editor = open("c.txt")

        waitForBlame(editor, ada)
        letEverythingSettle()
        assertEquals("d.txt was still waiting when it was left, so git never saw it", 3, blameRuns())
    }

    fun `test another document that keeps changing does not hold up the blame`() {
        write("a.txt", "one\n")
        commit("Add the file", daysAgo = 21)
        openProject()
        val console = EditorFactory.getInstance().createDocument("")
        val printing = AtomicBoolean(true)
        val printer = thread {
            while (printing.get()) {
                runInEdtAndWait { WriteCommandAction.runWriteCommandAction(project) { console.insertString(0, "log\n") } }
                Thread.sleep(20)
            }
        }
        try {
            waitForBlame(open("a.txt"), ada)
        } finally {
            printing.set(false)
            printer.join()
        }
    }
}
