package dev.toolbelt.diffbase

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.openapi.vcs.ProjectLevelVcsManager
import com.intellij.openapi.vfs.VfsUtil
import git4idea.repo.GitRepositoryManager
import java.nio.file.Files
import kotlinx.coroutines.runBlocking

/** The feature as a whole: pick a base, then edit, commit, switch and rebase. */
class SessionTest : GitTestCase() {
    /** What an editor shows: `+3` new line, `~3` changed line, `-3` old lines above line 3. Lines count from 1. */
    private fun shown(editor: Editor): String {
        val document = editor.document
        val old = editor.inlayModel.getBlockElementsInRange(0, document.textLength, GhostRenderer::class.java).map { inlay ->
            val line = document.getLineNumber(inlay.offset) + if (inlay.placement == Inlay.Placement.ABOVE_LINE) 1 else 2
            line to "-$line:" + inlay.renderer.lines.joinToString("|") { it.line.text }
        }
        val new = service.differences(editor).flatMap { difference ->
            difference.styles.mapIndexed { i, style -> (difference.lines.first + i + 1).let { it to (if (style.isNew) "+" else "~") + it } }
        }
        return (old + new).sortedBy { it.first }.joinToString(" ") { it.second }
    }

    private fun decorations(editor: Editor): Int =
        editor.markupModel.allHighlighters.size + editor.inlayModel.getBlockElementsInRange(0, Int.MAX_VALUE).size

    private val label: String get() = (service.status(repository)!!.resolution as Resolution.Found).label

    fun `test off is the default and nothing runs`() {
        repo.commit("a", "a.txt", "1\n")
        repo.write("a.txt", "2\n")
        register()
        val editor = open("a.txt")
        assertFalse(service.isRunning)
        assertEmpty(changes())
        assertEquals(0, decorations(editor))
    }

    fun `test uncommitted changes in files and in the editor`() {
        repo.write("same.txt", "1\n")
        repo.commit("a", "a.txt", "one\ntwo two\nthree\nfour\n")
        repo.write("a.txt", "zero\none\ntwo 2\nfour\n")
        repo.write("new.txt", "a\nb\n")
        register()
        val editor = open("a.txt")
        val new = open("new.txt")
        val same = open("same.txt")

        pick(Base.Uncommitted)
        assertEquals(listOf("A new.txt", "M a.txt"), changes())
        assertEquals("+1 -3:two two|three ~3", shown(editor))
        assertEquals("+1 +2", shown(new))
        assertEquals(0, decorations(same))
    }

    fun `test switching off removes everything at once, without waiting`() {
        repo.commit("a", "a.txt", "1\n")
        repo.write("a.txt", "2\n")
        register()
        val editor = open("a.txt")
        pick(Base.Uncommitted)
        assertTrue(decorations(editor) > 0)

        service.pick(repository, null)
        assertEquals(0, decorations(editor))
        assertFalse(service.isRunning)
        assertEmpty(changes())

        service.toggle(repository)
        settle()
        assertEquals("-1:1 +1", shown(editor))
    }

    fun `test the feature switch, off and on again`() {
        repo.commit("a", "a.txt", "1\n")
        repo.write("a.txt", "2\n")
        register()
        val editor = open("a.txt")
        pick(Base.Uncommitted)
        try {
            switchFeature(false)
            assertEquals(0, decorations(editor))
            assertFalse(service.isRunning)
            switchFeature(true)
            assertEquals("-1:1 +1", shown(editor))
        } finally {
            switchFeature(true)
        }
    }

    fun `test unsaved edits count, in the editor and in the list`() {
        repo.commit("a", "a.txt", "1\n2\n")
        register()
        val editor = open("a.txt")
        pick(Base.Uncommitted)
        assertEmpty(changes())

        edit(editor.document) { insertString(0, "0\n") }
        assertEquals("+1", shown(editor))
        assertEquals(listOf("M a.txt"), changes())

        edit(editor.document) { deleteString(0, 2) }
        assertEquals("", shown(editor))
        assertEmpty(changes())
    }

    fun `test undoing a saved change by hand takes the file off the list before it is saved`() {
        repo.commit("a", "a.txt", "1\n")
        repo.write("a.txt", "1\n2\n")
        register()
        val editor = open("a.txt")
        pick(Base.Uncommitted)
        assertEquals(listOf("M a.txt"), changes())

        edit(editor.document) { setText("1\n") }
        assertEmpty(changes())
        save(editor.document)
        waitUntil("the saved file is looked at") { service.isSettled }
        assertEmpty(changes())
        assertEquals(0, decorations(editor))
    }

    fun `test a renamed file is compared with its old self`() {
        repo.commit("a", "old/a.txt", "1\n2\n3\n4\n5\n6\n")
        repo.write("new/.keep", "")
        repo.git("mv", "old/a.txt", "new/b.txt")
        repo.write("new/b.txt", "1\n2\n3\nx\n4\n5\n6\n")
        repo.git("add", "--all")
        register()
        val editor = open("new/b.txt")
        pick(Base.Uncommitted)
        assertEquals("+4", shown(editor))
    }

    fun `test Windows line endings and another encoding are not changes`() {
        Files.write(repo.path.resolve("a.txt"), "ż\r\n2\r\n".toByteArray(Charsets.UTF_8))
        Files.write(repo.path.resolve("bom.txt"), byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "1\n".toByteArray())
        repo.commit("a")
        repo.write("a.txt", "ż\r\n2\r\n3\r\n")
        Files.write(repo.path.resolve("bom.txt"), byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "1\n2\n".toByteArray())
        register()
        pick(Base.Uncommitted)
        assertEquals("+3", shown(open("a.txt")))
        assertEquals("+2", shown(open("bom.txt")))
    }

    fun `test binary, ignored and very large files stay plain`() {
        repo.write("big.txt", "1\n".repeat(1000))
        repo.write("nul.txt", "a\u0000b\n")
        repo.commit("a")
        repo.write("big.txt", "2\n".repeat(1000))
        repo.write("nul.txt", "a\u0000c\n")
        repo.write("ignored/a.txt", "1\n")
        DiffBaseSettings.getInstance().update(DiffBaseSettings.Data(maxFileSizeKb = 1))
        register()
        pick(Base.Uncommitted)
        for (path in listOf("big.txt", "nul.txt", "ignored/a.txt")) assertEquals(path, "", shown(open(path)))

        val ignored = open("ignored/a.txt")
        edit(ignored.document) { insertString(0, "0\n") }
        assertEquals("", shown(ignored))
        assertEquals(listOf("M big.txt", "M nul.txt"), changes())
    }

    fun `test a commit moves the uncommitted base`() {
        repo.commit("a", "a.txt", "1\n")
        repo.write("a.txt", "2\n")
        register()
        val editor = open("a.txt")
        pick(Base.Uncommitted)
        assertEquals("-1:1 +1", shown(editor))

        repo.commit("b")
        refresh()
        assertEmpty(changes())
        assertEquals("", shown(editor))
    }

    fun `test the branch below, through an amend and a rebase`() {
        repo.git("switch", "--quiet", "-c", "one")
        repo.commit("one", "one.txt", "1\n")
        repo.git("switch", "--quiet", "-c", "two")
        repo.commit("two", "two.txt", "2\n")
        register()
        pick(Base.StackParent)
        assertEquals("one", label)
        assertEquals(listOf("A two.txt"), changes())

        repo.git("switch", "--quiet", "one")
        repo.commit("more", "more.txt", "1\n")
        repo.git("rebase", "--quiet", "one", "two")
        refresh()
        assertEquals("one", label)
        assertEquals(listOf("A two.txt"), changes())
    }

    fun `test each branch has its own base, and a checkout brings it back`() {
        val start = repo.head()
        repo.commit("a", "a.txt", "1\n")
        repo.git("switch", "--quiet", "-c", "feat/one/two")
        repo.commit("b", "b.txt", "1\n")
        register()
        val editor = open("b.txt")
        pick(Base.local("main"))
        assertEquals(listOf("A b.txt"), changes())
        assertEquals("+1", shown(editor))

        repo.git("switch", "--quiet", "main")
        refresh()
        assertNull(service.status(repository))
        assertEmpty(changes())
        pick(Base.Commit(start))
        assertEquals(listOf("A a.txt"), changes())

        repo.git("switch", "--quiet", "feat/one/two")
        refresh()
        assertEquals("main", label)
        assertEquals(listOf("A b.txt"), changes())
    }

    fun `test a renamed branch keeps its base`() {
        repo.git("switch", "--quiet", "-c", "feat/old")
        repo.commit("a", "a.txt", "1\n")
        register()
        pick(Base.local("main"))
        repo.git("branch", "-m", "feat/new")
        refresh()
        assertEquals("main", label)
        assertEquals(setOf("feat/new"), store.branches(repository.root.path))
    }

    fun `test a deleted base branch becomes a warning and nothing is highlighted`() {
        repo.git("switch", "--quiet", "-c", "feature")
        repo.commit("a", "a.txt", "1\n")
        register()
        val editor = open("a.txt")
        pick(Base.local("main"))
        assertEquals("+1", shown(editor))

        repo.git("branch", "-D", "main")
        refresh()
        assertEquals(Resolution.Missing("Branch main does not exist any more."), service.status(repository)!!.resolution)
        assertEmpty(changes())
        assertEquals("", shown(editor))
    }

    fun `test a rebase that stops half-way keeps the last base`() {
        repo.commit("a", "a.txt", "1\n")
        repo.git("switch", "--quiet", "-c", "feature")
        repo.commit("b", "a.txt", "2\n")
        repo.commit("c", "c.txt", "1\n")
        register()
        pick(Base.local("main"))
        val fork = (service.status(repository)!!.resolution as Resolution.Found).commit

        repo.git("switch", "--quiet", "main")
        repo.commit("d", "a.txt", "3\n")
        TestRepository.gitThatFails(repo.path, "rebase", "main", "feature")
        refresh()
        val status = service.status(repository)!!
        assertTrue(status.isPaused)
        assertEquals(fork, (status.resolution as Resolution.Found).commit)

        repo.write("a.txt", "4\n")
        repo.git("add", "--all")
        repo.git("rebase", "--continue")
        refresh()
        assertFalse(service.status(repository)!!.isPaused)
        assertEquals(repo.head("main"), (service.status(repository)!!.resolution as Resolution.Found).commit)
        assertEquals(listOf("A c.txt", "M a.txt"), changes())
    }

    fun `test a detached HEAD has a base of its own`() {
        val first = repo.commit("a", "a.txt", "1\n")
        repo.commit("b", "b.txt", "1\n")
        repo.git("switch", "--quiet", "--detach")
        register()
        pick(Base.Commit(first))
        assertEquals(listOf("A b.txt"), changes())
        repo.git("switch", "--quiet", "main")
        refresh()
        assertNull(service.status(repository))
    }

    fun `test two roots, one inside the other, each with its own base`() {
        repo.write(".gitignore", "inner/\n*.iml\n.idea/\n")
        repo.commit("ignore")
        val inner = TestRepository(repo.path.resolve("inner"))
        inner.commit("a", "a.txt", "1\n")
        inner.write("a.txt", "2\n")
        repo.write("b.txt", "1\n")
        val (outerRoot, innerRoot) = register(repo, inner)
        val editor = open("inner/a.txt")

        pick(Base.Uncommitted, innerRoot)
        assertEquals(listOf("M inner/a.txt"), changes())
        assertEquals("-1:1 +1", shown(editor))
        pick(Base.Uncommitted, outerRoot)
        assertEquals(listOf("A b.txt", "M inner/a.txt"), changes())
        pick(null, innerRoot)
        assertEquals(listOf("A b.txt"), changes())
        assertEquals("", shown(editor))
    }

    fun `test a submodule at another commit is listed as itself`() {
        val library = TestRepository(repo.path.resolveSibling("library-${repo.path.fileName}"))
        library.commit("a", "a.txt", "1\n")
        repo.git("-c", "protocol.file.allow=always", "submodule", "--quiet", "add", library.path.toString(), "lib")
        repo.commit("submodule")
        val inner = TestRepository(repo.path.resolve("lib"))
        inner.commit("b", "b.txt", "1\n")
        inner.write("c.txt", "1\n")
        val (outerRoot, innerRoot) = register(repo, inner)

        pick(Base.Uncommitted, outerRoot)
        assertEquals(listOf("M lib"), changes())
        pick(Base.Uncommitted, innerRoot)
        assertEquals(listOf("A lib/c.txt", "M lib"), changes())
    }

    fun `test a worktree has its own files and base`() {
        repo.commit("a", "a.txt", "1\n")
        val path = repo.path.resolve("ignored/tree")
        repo.git("worktree", "add", "--quiet", "-b", "side", path.toString())
        val tree = TestRepository(path)
        tree.write("a.txt", "2\n")
        val (_, side) = register(repo, tree)
        pick(Base.Uncommitted, side)
        assertEquals(listOf("M ignored/tree/a.txt"), changes())
    }

    fun `test a project without Git`() {
        store.turnOn("/somewhere/else", "main", Base.Uncommitted)
        service.startOrStop()
        val editor = open(".gitignore")
        assertEmpty(changes())
        assertEquals(0, decorations(editor))
        assertNull(service.currentRepository())
        assertFalse(DiffBaseWidgetFactory().isAvailable(project))
    }

    fun `test a root that is no longer mapped goes away`() {
        repo.write("a.txt", "1\n")
        register()
        pick(Base.Uncommitted)
        assertEquals(listOf("A a.txt"), changes())
        ProjectLevelVcsManager.getInstance(project).setDirectoryMappings(emptyList())
        waitUntil("the root is gone") { GitRepositoryManager.getInstance(project).repositories.isEmpty() && changes().isEmpty() }
    }

    fun `test files changed on disk are noticed`() {
        repo.commit("a", "a.txt", "1\n")
        register()
        pick(Base.Uncommitted)
        assertEmpty(changes())
        file("a.txt")
        repo.write("a.txt", "2 longer\n")
        VfsUtil.markDirtyAndRefresh(false, true, true, file(repo.path))
        waitUntil("the file is listed") { changes() == listOf("M a.txt") }
    }

    fun `test a file changed in the inner of two roots is noticed there`() {
        repo.write(".gitignore", "inner/\n*.iml\n.idea/\n")
        repo.commit("ignore")
        val inner = TestRepository(repo.path.resolve("inner"))
        inner.commit("a", "a.txt", "1\n")
        val (outerRoot, innerRoot) = register(repo, inner)
        pick(Base.Uncommitted, outerRoot)
        pick(Base.Uncommitted, innerRoot)
        file("inner/a.txt")
        inner.write("a.txt", "2 longer\n")
        VfsUtil.markDirtyAndRefresh(false, true, true, file(repo.path))
        waitUntil("the file is listed") { changes() == listOf("M inner/a.txt") }
    }

    fun `test split editors show the same and a closed one leaves nothing behind`() {
        repo.commit("a", "a.txt", "1\n")
        repo.write("a.txt", "2\n")
        register()
        pick(Base.Uncommitted)
        val editor = open("a.txt")
        val other = EditorFactory.getInstance()
            .createEditor(editor.document, project, EditorKind.MAIN_EDITOR) as EditorImpl
        try {
            settle()
            assertEquals(shown(editor), shown(other))
            assertEquals("-1:1 +1", shown(other))
        } finally {
            EditorFactory.getInstance().releaseEditor(other)
        }
        edit(editor.document) { insertString(document(editor), "3\n") }
        assertEquals("-1:1 +1 +2", shown(editor))
    }

    private fun document(editor: Editor): Int = editor.document.textLength

    fun `test new colours right after an edit, before the next comparison`() {
        repo.commit("a", "a.txt", "one two\nb\n")
        repo.write("a.txt", "one three\nb\nc c c c\n")
        register()
        val editor = open("a.txt")
        pick(Base.Uncommitted)
        WriteCommandAction.runWriteCommandAction(project) { editor.document.setText("x") }
        val scheme = EditorColorsManager.getInstance().globalScheme
        ApplicationManager.getApplication().messageBus.syncPublisher(EditorColorsManager.TOPIC).globalSchemeChange(scheme)
        settle()
        assertEquals("-1:one two|b +1", shown(editor))
    }

    fun `test the startup activity brings a stored base back`() {
        repo.write("a.txt", "1\n")
        register()
        store.turnOn(repository.root.path, "main", Base.Uncommitted)
        inBackground { runBlocking { DiffBaseStartup().execute(project) } }
        settle()
        assertEquals(listOf("A a.txt"), changes())
    }
}
