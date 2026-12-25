package nz.adjmunro.toolbelt.blame

import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorCustomElementRenderer
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.InlayProperties
import com.intellij.openapi.editor.VisualPosition
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.testFramework.EditorTestUtil
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import java.awt.datatransfer.DataFlavor
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.time.Duration
import kotlin.time.TimeMark
import kotlin.time.TimeSource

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

    fun `test a long text adds no visual line when soft wraps are turned on`() {
        val code = "word ".repeat(12).trim()
        write("a.txt", "$code\n$code\n$code $code\n")
        commit("A message that is much too long to fit next to the code", daysAgo = 21)
        openProject()
        val editor = open("a.txt")
        waitForBlame(editor, "Ada, 3 weeks ago · A message that is much too long to fit next to the code")
        val inlay = editor.blameInlays().single()

        runInEdtAndWait {
            // Room for all of the code, and only a few characters of the blame.
            assertTrue("the last line wraps", EditorTestUtil.configureSoftWraps(editor, code.length + 8))
            assertSame("made before the wraps were on", inlay, editor.blameInlays().single())
            assertEquals(1, editor.offsetToVisualPosition(editor.document.getLineStartOffset(1)).line)
            assertEquals("on the code's own row", 0, inlay.visualPosition.line)
        }
    }

    fun `test the blame comes after every other hint on the line`() {
        write("a.txt", "one\n")
        commit("Add the file", daysAgo = 21)
        openProject()
        val editor = open("a.txt")
        waitForBlame(editor, ada)

        runInEdtAndWait {
            // Mismatch hints use -1000, and keep off a row of their own only while soft wraps are on.
            val hints = listOf(true, false).flatMap { noWrap ->
                listOf(-1000, 0, 1000).map { priority ->
                    editor.inlayModel.addAfterLineEndElement(3, InlayProperties().priority(priority).disableSoftWrapping(noWrap), Hint())
                }
            }
            val onLine = editor.inlayModel.getAfterLineEndElementsForLogicalLine(0)
            assertEquals(hints.size + 1, onLine.size)
            assertSame(editor.blameInlays().single(), onLine.last())
        }
    }

    fun `test a collapsed line shows the blame of the line the caret is on`() {
        write("a.txt", "fun a() {\n  one\n}\nlast\n")
        commit("Add the file", daysAgo = 21)
        write("a.txt", "fun a() {\n  one\n} // end\nlast\n")
        commit("Mark the end", author = "Grace", daysAgo = 3)
        openProject()
        val editor = open("a.txt")
        waitForBlame(editor, ada)

        val fold = runInEdtAndGet { EditorTestUtil.addFoldRegion(editor, 8, 17, "{...}", true) }
        waitFor("visible after folding", ada) { editor.visibleBlame() }

        // The row is made of three lines. Its tail belongs to the last of them.
        runInEdtAndWait { editor.caretModel.moveToOffset(20) }
        waitFor("at the tail", "Grace, 3 days ago · Mark the end") { editor.visibleBlame() }
        runInEdtAndWait { editor.caretModel.moveToOffset(3) }
        waitFor("at the head", ada) { editor.visibleBlame() }

        runInEdtAndWait { editor.foldingModel.runBatchFoldingOperation { fold.isExpanded = true } }
        waitFor("line of the text after unfolding", 0) { editor.blameLine() }
        assertEquals(ada, editor.visibleBlame())
    }

    fun `test folds that share a row are followed to its end`() {
        write("a.txt", "a {\n1\n} b {\n2\n}\nlast\n")
        commit("Add the file", daysAgo = 21)
        openProject()
        val editor = open("a.txt")
        waitForBlame(editor, ada)

        runInEdtAndWait {
            EditorTestUtil.addFoldRegion(editor, 2, 7, "{...}", true)
            EditorTestUtil.addFoldRegion(editor, 10, 15, "{...}", true)
        }

        waitFor("line of the text", 4) { editor.blameLine() }
        assertEquals(ada, editor.visibleBlame())
    }

    fun `test a second caret leaves the blame alone until it becomes the main one`() {
        write("a.txt", "one\ntwo\nthree\n")
        commit("Add the file", daysAgo = 21)
        write("a.txt", "one\nTWO\nthree\n")
        commit("Shout two", author = "Grace", daysAgo = 3)
        openProject()
        val editor = open("a.txt")
        waitForBlame(editor, ada)
        val inlay = editor.blameInlays().single()

        val second = runInEdtAndGet {
            val second = checkNotNull(editor.caretModel.addCaret(VisualPosition(1, 0), false))
            second.moveToOffset(9)
            assertEquals(listOf(inlay), editor.blameInlays())
            second
        }
        letEverythingSettle()
        assertEquals(listOf(inlay), editor.blameInlays())

        // Closing the main caret hands its role to the other one, which does not move.
        runInEdtAndWait {
            second.moveToOffset(5)
            editor.caretModel.removeCaret(editor.caretModel.primaryCaret)
            assertSame(second, editor.caretModel.primaryCaret)
        }
        waitForBlame(editor, "Grace, 3 days ago · Shout two")
    }

    fun `test an update that changes nothing keeps the same inlay`() {
        write("a.txt", "one\ntwo\n")
        commit("Add the file", daysAgo = 21)
        openProject()
        val editor = open("a.txt")
        waitForBlame(editor, ada)
        val inlay = editor.blameInlays().single()

        runInEdtAndWait { editor.caretModel.moveToOffset(2) }
        letEverythingSettle()
        refreshNow()
        assertSame("replacing it would make the editor flicker", inlay, editor.blameInlays().single())

        // New wording, same inlay.
        BlameSettings.getInstance().change { it.copy(showAuthor = false) }
        waitForBlame(editor, "3 weeks ago · Add the file")
        assertSame(inlay, editor.blameInlays().single())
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

    fun `test a slow git runs once per file and off the EDT, however often it is asked for`() {
        write("a.txt", "one\ntwo\nthree\n")
        commit("Add the file", daysAgo = 21)
        openProject()
        holdGitBlame()
        val editor = open("a.txt")
        waitFor("git blame started", 1) { blameRuns() }

        // Git cannot finish yet, so an EDT that waited for it would hang here.
        repeat(5) {
            editor.moveTo(it % 3)
            refreshNow()
        }
        assertNull("git is still busy", editor.inlineBlame())

        releaseGitBlame()
        waitForBlame(editor, ada)
        letEverythingSettle()
        assertEquals(1, blameRuns())
    }

    fun `test leaving a file and coming back while git is busy still ends with its blame`() {
        val names = listOf("a.txt", "b.txt", "c.txt", "d.txt")
        names.forEach { write(it, "one\n") }
        commit("Add the file", daysAgo = 21)
        openProject()
        holdGitBlame()

        // Two run at once. The third has to wait its turn, and so does the fourth.
        open("a.txt")
        waitFor("git blame runs", 1) { blameRuns() }
        open("b.txt")
        waitFor("git blame runs", 2) { blameRuns() }
        open("c.txt")
        refreshNow()
        open("d.txt")
        refreshNow()
        val editor = open("c.txt")
        refreshNow()
        releaseGitBlame()

        waitForBlame(editor, ada)
        letEverythingSettle()
        assertEquals("d.txt was still waiting when it was left, so git never saw it", 3, blameRuns())
    }

    fun `test one failed update is reported once and the next one works`() {
        write("a.txt", "one\ntwo\n")
        commit("Add the file", daysAgo = 21)
        openProject()
        val annotations = project.service<BlameAnnotations>()
        // Asked for the age of a failure on each update, so it can fail every one.
        annotations.clock = object : TimeSource {
            override fun markNow() = object : TimeMark {
                override fun elapsedNow(): Duration = error("broken clock")
            }
        }
        breakGitBlame()
        val errors = Collections.synchronizedList(mutableListOf<String>())
        val collector = object : LoggedErrorProcessor() {
            override fun processError(category: String, message: String, details: Array<out String>, t: Throwable?): Set<Action> {
                errors += message
                return Action.NONE
            }
        }
        LoggedErrorProcessor.executeWith(collector).use {
            val editor = open("a.txt")
            waitFor("errors", 1) { errors.size }
            editor.moveTo(1)
            letEverythingSettle()
            assertEquals(errors.toString(), 1, errors.size)

            repairGitBlame()
            annotations.forgetFailures()
            editor.moveTo(0)
            waitForBlame(editor, ada)
        }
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

    private class Hint : EditorCustomElementRenderer {
        override fun calcWidthInPixels(inlay: Inlay<*>) = 10
    }

    /** The text, if the editor has a place on screen for it. */
    private fun Editor.visibleBlame(): String? = runInEdtAndGet { blameInlays().singleOrNull()?.takeIf { it.bounds != null }?.renderer?.text }

    private fun Editor.blameLine(): Int? = runInEdtAndGet { blameInlays().singleOrNull()?.let { document.getLineNumber(it.offset) } }
}
