package nz.adjmunro.toolbelt.blame

import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.runInEdtAndWait
import java.nio.file.Files

/** Changes to the repository made while the file is open, all with the real git outside the IDE. */
class BlameRefreshTest : GitBlameTestCase() {
    fun `test a commit turns uncommitted lines into committed ones`() {
        write("a.txt", "one\n")
        commit("Add the file", daysAgo = 21)
        openProject()
        val editor = open("a.txt")
        waitForBlame(editor, "Ada, 3 weeks ago · Add the file")
        editor.type(0, "zero\n")
        editor.moveTo(0)
        waitForBlame(editor, "Uncommitted")

        save()
        commit("Add zero", author = "Grace")
        syncWithDisk()

        waitForBlame(editor, "Grace, just now · Add zero")
        editor.moveTo(1)
        waitForBlame(editor, "Ada, 3 weeks ago · Add the file")
    }

    fun `test amending changes the message`() {
        write("a.txt", "one\n")
        commit("Tpyo", daysAgo = 21)
        openProject()
        val editor = open("a.txt")
        waitForBlame(editor, "Ada, 3 weeks ago · Tpyo")

        git("commit", "-q", "--amend", "-m", "Typo")
        syncWithDisk()

        // Amending keeps the author date.
        waitForBlame(editor, "Ada, 3 weeks ago · Typo")
    }

    fun `test checking out another branch follows the file on disk`() {
        write("a.txt", "one\ntwo\n")
        commit("Add the file", daysAgo = 21)
        git("checkout", "-q", "-b", "other")
        write("a.txt", "zero\none\nTWO\n")
        commit("Other branch", author = "Grace", daysAgo = 3)
        git("checkout", "-q", "main")
        openProject()
        val editor = open("a.txt", line = 1)
        waitForBlame(editor, "Ada, 3 weeks ago · Add the file")

        git("checkout", "-q", "other")
        syncWithDisk()
        editor.waitForText("zero\none\nTWO\n")
        editor.moveTo(2)
        waitForBlame(editor, "Grace, 3 days ago · Other branch")

        git("checkout", "-q", "main")
        syncWithDisk()
        editor.waitForText("one\ntwo\n")
        editor.moveTo(1)
        waitForBlame(editor, "Ada, 3 weeks ago · Add the file")
    }

    fun `test a rebase gives the line its new commit`() {
        write("a.txt", "one\n")
        commit("Add the file", daysAgo = 21)
        git("checkout", "-q", "-b", "feature")
        write("a.txt", "one\ntwo\n")
        val before = commit("Add two", author = "Grace", daysAgo = 3)
        git("checkout", "-q", "main")
        write("b.txt", "b\n")
        commit("Main moves on")
        git("checkout", "-q", "feature")
        openProject()
        val editor = open("a.txt", line = 1)
        waitForBlame(editor, "Grace, 3 days ago · Add two")
        assertEquals(before, shownHash())

        git("rebase", "-q", "main")
        syncWithDisk()

        val after = git("rev-parse", "HEAD")
        assertFalse(before == after)
        waitFor("commit", after) { shownHash() }
        waitForBlame(editor, "Grace, 3 days ago · Add two")
    }

    fun `test a file changed by another program is mapped through the change`() {
        write("a.txt", "one\ntwo\n")
        commit("Add the file", daysAgo = 21)
        openProject()
        val editor = open("a.txt", line = 1)
        waitForBlame(editor, "Ada, 3 weeks ago · Add the file")

        write("a.txt", "new\none\ntwo\n")
        syncWithDisk()
        editor.waitForText("new\none\ntwo\n")
        editor.moveTo(0)
        waitForBlame(editor, "Uncommitted")
        editor.moveTo(2)
        waitForBlame(editor, "Ada, 3 weeks ago · Add the file")
    }

    fun `test a new file gets blame once it is committed`() {
        write("a.txt", "one\n")
        commit("Add the file")
        write("new.txt", "n\n")
        openProject()
        val editor = open("new.txt")
        letEverythingSettle()
        assertNull(editor.inlineBlame())

        commit("Add new", author = "Grace")
        syncWithDisk()

        waitForBlame(editor, "Grace, just now · Add new")
    }

    fun `test git init in an open project is picked up`() {
        val late = Files.createDirectory(repo.resolveSibling("late"))
        write("a.txt", "one\n", dir = late)
        openProject(late)
        val editor = open("a.txt", dir = late)
        letEverythingSettle()
        assertNull(editor.inlineBlame())

        git("init", "-q", dir = late)
        commit("Add the file", dir = late)
        // The IDE offers to add the root, which changes the mappings.
        openProject()
        openProject(late)

        waitForBlame(editor, "Ada, just now · Add the file")
        assertNoNotifications()
    }

    private fun shownHash(): String? = (shownBlame() as? LineBlame.Committed)?.hash
}
