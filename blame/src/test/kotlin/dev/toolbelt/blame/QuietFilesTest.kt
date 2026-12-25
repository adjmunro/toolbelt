package dev.toolbelt.blame

import com.intellij.openapi.application.Experiments
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.vcs.impl.LineStatusTrackerManager
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

/** Files that are awkward to blame. Either the right answer or silence, never an error. */
class QuietFilesTest : GitBlameTestCase() {
    fun `test untracked, ignored, staged and binary files show nothing`() {
        write(".gitignore", "ignored.txt\n")
        write("a.txt", "one\n")
        Files.write(repo.resolve("image.png"), byteArrayOf(0, 1, 2, 3))
        commit("Add the file")
        write("ignored.txt", "x\n")
        write("untracked.txt", "x\n")
        write("staged.txt", "x\n")
        git("add", "staged.txt")
        openProject()

        // Shows that blame works here at all.
        waitForBlame(open("a.txt"), "Ada, just now · Add the file")
        val runs = blameRuns()
        for (name in listOf("ignored.txt", "untracked.txt", "staged.txt")) {
            val editor = open(name)
            letEverythingSettle()
            assertNull(name, editor.inlineBlame())
            assertNull(name, statusText())
        }
        runInEdtAndWait { FileEditorManager.getInstance(project).openFile(file(repo.resolve("image.png")), true) }
        letEverythingSettle()
        assertNull("image.png", statusText())
        assertEquals("git blame is not even tried", runs, blameRuns())
        assertNoNotifications()
    }

    fun `test a file outside any repository shows nothing`() {
        write("a.txt", "one\n")
        commit("Add the file")
        val outside = Files.createDirectory(repo.resolveSibling("outside"))
        write("b.txt", "x\n", dir = outside)
        openProject()

        val editor = open("b.txt", dir = outside)
        letEverythingSettle()

        assertNull(editor.inlineBlame())
        assertNoNotifications()
    }

    fun `test a repository without commits shows nothing`() {
        write("a.txt", "one\n")
        openProject()

        val editor = open("a.txt")
        letEverythingSettle()

        assertNull(editor.inlineBlame())
        assertEquals(0, blameRuns())
        assertNoNotifications()
    }

    fun `test an empty file shows nothing`() {
        write("a.txt", "")
        commit("Add an empty file")
        openProject()

        val editor = open("a.txt")
        letEverythingSettle()

        assertNull(editor.inlineBlame())
        assertNoNotifications()
    }

    fun `test a file without a final line break`() {
        write("a.txt", "one\ntwo")
        commit("Add the file")
        openProject()

        waitForBlame(open("a.txt", line = 1), "Ada, just now · Add the file")
    }

    fun `test a file with Windows line endings`() {
        write("a.txt", "one\r\ntwo\r\n")
        commit("Add the file")
        openProject()

        waitForBlame(open("a.txt", line = 1), "Ada, just now · Add the file")
    }

    fun `test a renamed file keeps its history before and after the commit`() {
        write("old.txt", "one\ntwo\nthree\nfour\n")
        commit("Add the file", daysAgo = 21)
        git("mv", "old.txt", "new.txt")
        openProject()

        val editor = open("new.txt")
        waitForBlame(editor, "Ada, 3 weeks ago · Add the file")

        commit("Rename it", author = "Grace")
        syncWithDisk()
        letEverythingSettle()
        waitForBlame(editor, "Ada, 3 weeks ago · Add the file")
        assertNoNotifications()
    }

    fun `test a submodule`() {
        val library = newRepository("library")
        write("lib.txt", "one\n", dir = library)
        commit("Add the library", author = "Grace", daysAgo = 3, dir = library)
        write("a.txt", "one\n")
        commit("Add the file")
        git("submodule", "add", "-q", library.toString(), "lib")
        commit("Add the submodule")

        // As its own root, which is what the IDE sets up.
        openProject(repo, repo.resolve("lib"))
        waitForBlame(open("lib/lib.txt"), "Grace, 3 days ago · Add the library")
        assertNoNotifications()
    }

    fun `test a submodule the IDE was not told about is quiet`() {
        val library = newRepository("library")
        write("lib.txt", "one\n", dir = library)
        commit("Add the library", dir = library)
        write("a.txt", "one\n")
        commit("Add the file")
        git("submodule", "add", "-q", library.toString(), "lib")
        commit("Add the submodule")
        openProject()

        val editor = open("lib/lib.txt")
        letEverythingSettle()

        assertNull(editor.inlineBlame())
        assertNoNotifications()
    }

    fun `test a linked worktree blames its own branch`() {
        write("a.txt", "one\n")
        commit("Add the file", daysAgo = 21)
        val worktree = repo.resolveSibling("worktree")
        git("worktree", "add", "-q", "-b", "side", worktree.toString())
        write("a.txt", "ONE\n", dir = worktree)
        commit("On the side", author = "Grace", daysAgo = 3, dir = worktree)
        openProject(worktree)

        waitForBlame(open("a.txt", dir = worktree), "Grace, 3 days ago · On the side")
        assertNoNotifications()
    }

    fun `test a shallow clone credits the oldest commit it has`() {
        write("a.txt", "one\ntwo\n")
        commit("Add the file", daysAgo = 21)
        write("a.txt", "one\nTWO\n")
        commit("Change two", author = "Grace", daysAgo = 3)
        val shallow = repo.resolveSibling("shallow")
        git("clone", "-q", "--depth", "1", "file://$repo", shallow.toString())
        openProject(shallow)

        waitForBlame(open("a.txt", dir = shallow), "Grace, 3 days ago · Change two")
        assertNoNotifications()
    }

    fun `test a file with many lines`() {
        write("big.txt", (1..50_000).joinToString("\n", postfix = "\n") { "line $it" })
        commit("Add a big file")
        openProject()

        waitForBlame(open("big.txt", line = 49_999), "Ada, just now · Add a big file")
        assertNoNotifications()
    }

    fun `test the preview of a file too large to load is not blamed`() {
        write("huge.txt", "0123456789abcde\n".repeat(1_600_000))
        commit("Add a huge file")
        openProject()
        // With this on, such files open in a viewer that is not a text editor.
        val viewer = "new.large.text.file.viewer"
        val before = Experiments.getInstance().isFeatureEnabled(viewer)
        Experiments.getInstance().setFeatureEnabled(viewer, false)
        try {
            val editor = open("huge.txt")
            assertTrue(runInEdtAndGet { FileDocumentManager.getInstance().isPartialPreviewOfALargeFile(editor.document) })
            letEverythingSettle()

            assertNull(editor.inlineBlame())
            assertEquals(0, blameRuns())
            assertNoNotifications()
        } finally {
            Experiments.getInstance().setFeatureEnabled(viewer, before)
        }
    }

    fun `test a file added again after it was deleted is not blamed on the deletion`() {
        write("a.txt", "one\n")
        write("b.txt", "one\n")
        commit("Add the files")
        git("rm", "-q", "a.txt")
        commit("Delete a")
        write("a.txt", "again\n")
        git("add", "a.txt")
        openProject()

        val editor = open("a.txt")
        letEverythingSettle()

        assertNull(editor.inlineBlame())
        assertEquals("git blame would only fail", 0, blameRuns())
    }

    fun `test old Mac line breaks, which git does not count, show nothing rather than the wrong commit`() {
        // Four lines in the editor, two in git.
        write("a.txt", "one\rtwo\nthree\n")
        commit("Add the file")
        write("a.txt", "one\rtwo\nTHREE\n")
        commit("Change three", author = "Grace")
        openProject()
        val editor = open("a.txt", line = 1)
        fun blame() = runInEdtAndGet { project.service<BlameAnnotations>().blame(editor.document, 1) }
        waitFor("loaded", true) { blame() != LineBlame.NotLoaded }
        assertEquals(LineBlame.NotReady, blame())

        // An edit makes the IDE load HEAD's text, and the lines then go through the change tracker.
        editor.type(runInEdtAndGet { editor.document.textLength }, "four")
        waitFor("HEAD's text is loaded", true) {
            runInEdtAndGet { LineStatusTrackerManager.getInstance(project).getLineStatusTracker(editor.document)?.isOperational() }
        }
        assertEquals(LineBlame.NotReady, blame())
        refreshNow()
        assertNull(editor.inlineBlame())
        assertNull(statusText())
    }

    fun `test a failure is tried again after a minute`() {
        write("a.txt", "one\ntwo\nthree\n")
        commit("Add the file")
        openProject()
        val clock = TestTimeSource()
        project.service<BlameAnnotations>().clock = clock
        breakGitBlame()
        val editor = open("a.txt")
        letEverythingSettle()
        assertEquals(1, blameRuns())
        repairGitBlame()

        clock += 59.seconds
        editor.moveTo(1)
        letEverythingSettle()
        assertEquals("too soon", 1, blameRuns())

        clock += 2.seconds
        editor.moveTo(2)
        waitForBlame(editor, "Ada, just now · Add the file")
    }

    fun `test git failing is quiet and not repeated on every caret move`() {
        write("a.txt", "one\ntwo\nthree\n")
        commit("Add the file")
        openProject()
        breakGitBlame()

        val editor = open("a.txt")
        letEverythingSettle()
        repeat(3) {
            editor.moveTo(it)
            letEverythingSettle()
        }

        assertNull(editor.inlineBlame())
        assertEquals(1, blameRuns())
        assertNoNotifications()
    }

    private fun newRepository(name: String): Path =
        Files.createDirectory(repo.resolveSibling(name)).also { git("init", "-q", "-b", "main", dir = it) }
}
