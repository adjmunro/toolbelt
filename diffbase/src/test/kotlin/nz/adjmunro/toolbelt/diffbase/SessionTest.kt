package nz.adjmunro.toolbelt.diffbase

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.openapi.extensions.DefaultPluginDescriptor
import com.intellij.openapi.fileEditor.impl.text.TextEditorProvider
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vcs.ProjectLevelVcsManager
import com.intellij.openapi.vcs.changes.ChangeListManager
import com.intellij.openapi.vcs.changes.VcsDirtyScopeManager
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.serviceContainer.ComponentManagerImpl
import git4idea.repo.GitRepositoryManager
import java.nio.file.Files
import java.nio.file.Path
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

    fun `test switching one branch off is at once too, while another one keeps its base`() {
        repo.commit("a", "a.txt", "1\n")
        repo.write("a.txt", "2\n")
        register()
        store.turnOn(repository.root.path, "another", Base.Uncommitted)
        val editor = open("a.txt")
        pick(Base.Uncommitted)

        service.pick(repository, null)
        // Nothing has been dispatched and the worker had no chance to help.
        assertEquals(0, decorations(editor))
        assertEmpty(changes())
        assertTrue(service.isRunning)
        settle()
        assertEquals(0, decorations(editor))
    }

    fun `test switching off stops a running git and removes the copy of the index`() {
        repo.commit("a", "a.txt", "1\n")
        register()
        fun copies() = Files.list(Path.of(System.getProperty("java.io.tmpdir"))).use { files ->
            files.filter { it.fileName.toString().startsWith("toolbelt-diffbase") }.toList().toSet()
        }
        val others = copies()
        val process = repo.path.resolveSibling("pid-${repo.path.fileName}")
        withGitLog("case \"$*\" in *--name-status*) echo $$ > '$process'; exec sleep 60 ;; esac") {
            service.pick(repository, Base.Uncommitted)
            waitUntil("git runs") { Files.exists(process) && Files.readString(process).endsWith("\n") }
            val handle = ProcessHandle.of(Files.readString(process).trim().toLong())
            assertTrue(handle.get().isAlive)
            assertSize(1, copies() - others)
            service.pick(repository, null)
            waitUntil("git is stopped") { !handle.get().isAlive }
            waitUntil("the copy is gone") { (copies() - others).isEmpty() }
        }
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

    fun `test unloading the plugin clears the editor without its settings, which are gone by then`() {
        repo.commit("a", "a.txt", "1\n")
        repo.write("a.txt", "2\n")
        register()
        val editor = open("a.txt")
        editor.settings.isCaretRowShown = true
        pick(Base.Uncommitted)
        assertTrue(decorations(editor) > 0)
        val application = ApplicationManager.getApplication() as ComponentManagerImpl
        val settings = DiffBaseSettings.getInstance()
        application.unregisterService(DiffBaseSettings::class.java)
        try {
            // Asking for the settings now fails, as it does in an IDE that is unloading the plugin.
            Disposer.dispose(service)
        } finally {
            application.registerServiceInstance(DiffBaseSettings::class.java, settings, DefaultPluginDescriptor("test"))
        }
        assertEquals(0, decorations(editor))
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

    fun `test a stopped rebase is noticed after a visit to another branch`() {
        repo.commit("a", "a.txt", "1\n")
        val fork = repo.head()
        repo.git("switch", "--quiet", "-c", "feature")
        repo.commit("b", "a.txt", "2\n")
        register()
        pick(Base.local("main"))
        repo.git("switch", "--quiet", "main")
        refresh()
        repo.commit("d", "a.txt", "3\n")
        TestRepository.gitThatFails(repo.path, "rebase", "main", "feature")
        refresh()
        val status = service.status(repository)!!
        assertTrue(status.isPaused)
        assertEquals(fork, (status.resolution as Resolution.Found).commit)
    }

    fun `test a project opened in the middle of a rebase gets the base from before it`() {
        repo.git("switch", "--quiet", "-c", "one")
        val one = repo.commit("one", "a.txt", "1\n")
        repo.git("switch", "--quiet", "-c", "two")
        repo.commit("two", "a.txt", "2\n")
        repo.git("switch", "--quiet", "main")
        repo.commit("d", "a.txt", "3\n")
        repo.git("switch", "--quiet", "two")
        TestRepository.gitThatFails(repo.path, "rebase", "main")
        register()
        store.turnOn(repository.root.path, "two", Base.StackParent)
        service.startOrStop()
        settle()
        assertTrue(service.status(repository)!!.isPaused)
        assertEquals(one, (service.status(repository)!!.resolution as Resolution.Found).commit)
        assertEquals("one", inBackground { runBlocking { service.findParent(repository) } }!!.name)
    }

    fun `test a rebase of a detached HEAD keeps the base as well`() {
        val fork = repo.commit("a", "a.txt", "1\n")
        repo.git("switch", "--quiet", "--detach")
        repo.commit("b", "a.txt", "2\n")
        register()
        pick(Base.local("main"))
        val detached = repo.head()
        repo.git("switch", "--quiet", "main")
        repo.commit("d", "a.txt", "3\n")
        repo.git("switch", "--quiet", "--detach", detached)
        TestRepository.gitThatFails(repo.path, "rebase", "main")
        refresh()
        assertTrue(service.status(repository)!!.isPaused)
        assertEquals(fork, (service.status(repository)!!.resolution as Resolution.Found).commit)
    }

    fun `test uncommitted means HEAD while a rebase is stopped`() {
        repo.commit("a", "a.txt", "1\n")
        repo.git("switch", "--quiet", "-c", "feature")
        repo.commit("b", "a.txt", "2\n")
        register()
        pick(Base.Uncommitted)
        repo.git("switch", "--quiet", "main")
        repo.commit("d", "d.txt", "3\n")
        repo.commit("e", "a.txt", "3\n")
        repo.git("switch", "--quiet", "feature")
        TestRepository.gitThatFails(repo.path, "rebase", "main")
        refresh()
        // d.txt is in HEAD by now. Only the conflict is uncommitted.
        assertEquals(listOf("M a.txt"), changes())
        assertFalse(service.status(repository)!!.isPaused)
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
        val (outerRoot, innerRoot) = register(repo, inner)

        // Files changed inside are no business of the outer root.
        inner.write("a.txt", "2 longer\n")
        repo.commit("the commit of the submodule")
        pick(Base.Uncommitted, outerRoot)
        refresh()
        assertEmpty(changes())
        // This changes no file on disk, except in the Git folder.
        inner.commit("c")
        refresh()
        assertEquals(listOf("M lib"), changes())
        inner.write("c.txt", "1\n")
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

    private fun stack() {
        repo.git("switch", "--quiet", "-c", "one")
        repo.commit("one", "one.txt", "1\n")
        repo.git("switch", "--quiet", "-c", "two")
        repo.commit("two", "two.txt", "1\n")
    }

    fun `test a new parent recorded by Graphite is noticed`() {
        stack()
        val database = repo.path.resolve(".git/.graphite_metadata.db")
        BaseResolverTest.writeGraphite(database, mapOf("two" to ("main" to null)))
        register()
        pick(Base.StackParent)
        assertEquals(listOf("A one.txt", "A two.txt"), changes())
        // What "gt track --parent one" does.
        BaseResolverTest.sqlite(database, "UPDATE branch_metadata SET parent_branch_name='one';")
        refresh()
        assertEquals(listOf("A two.txt"), changes())
    }

    fun `test a new parent recorded by gh stack is noticed`() {
        stack()
        register()
        pick(Base.StackParent)
        assertEquals("one", label)
        repo.write(".git/gh-stack", """{"stacks":[{"trunk":{"branch":"main"},"branches":[{"branch":"two"}]}]}""")
        refresh()
        assertEquals("main", label)
        assertEquals(listOf("A one.txt", "A two.txt"), changes())
    }

    fun `test a damaged Graphite database doesn't stop the feature`() {
        stack()
        val database = repo.path.resolve(".git/.graphite_metadata.db")
        BaseResolverTest.writeGraphite(database, mapOf("two" to ("main" to null)))
        val bytes = Files.readAllBytes(database)
        // The only record is at the end of the file, and starts with its length.
        val page = bytes.size - (bytes.size % 4096).let { if (it == 0) 4096 else it }
        val pages = (4096..page step 4096).filter { bytes[it].toInt() == 0x0D && bytes[it + 4].toInt() == 1 }
        for (start in pages) {
            val cell = start + bytes[start + 8].toUByte().toInt() * 256 + bytes[start + 9].toUByte().toInt()
            byteArrayOf(0x87.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0x7F).copyInto(bytes, cell)
        }
        assertNotEmpty(pages)
        Files.write(database, bytes)
        register()
        pick(Base.StackParent)
        assertEquals(listOf("A two.txt"), changes())
        repo.commit("three", "three.txt", "1\n")
        refresh()
        assertEquals(listOf("A three.txt", "A two.txt"), changes())
    }

    fun `test a file moved while it has unsaved changes leaves nothing at its old path`() {
        repo.commit("a", "dir/a.txt", "1\n")
        register()
        val editor = open("dir/a.txt")
        pick(Base.Uncommitted)
        edit(editor.document) { insertString(0, "0\n") }
        assertEquals(listOf("M dir/a.txt"), changes())
        WriteAction.run<Throwable> { file("dir/a.txt").move(this, VfsUtil.createDirectories("${file(repo.path).path}/other")) }
        waitUntil("the move is listed") { service.isSettled && changes() == listOf("A other/a.txt", "D dir/a.txt") }

        // Only the unsaved line is left to list, and only where the file is now.
        repo.commit("moved")
        refresh()
        assertEquals(listOf("M other/a.txt"), changes())
        save(editor.document)
        repo.commit("saved")
        refresh()
        assertEmpty(changes())
    }

    private fun isIgnored(path: String) = ChangeListManager.getInstance(project).isIgnoredFile(file(path))

    fun `test files that Git ignores don't make it run, but a tracked one next to them does`() {
        repo.write("ignored/build/seed.txt", "")
        repo.write("ignored/kept/a.txt", "1\n")
        repo.git("add", "--force", "ignored/kept/a.txt")
        repo.commit("a")
        register()
        VcsDirtyScopeManager.getInstance(project).markEverythingDirty()
        waitUntil("the IDE knows what is ignored") { isIgnored("ignored/build/seed.txt") }
        withGitLog { log ->
            fun runs() = log().count { "--name-status" in it || "ls-files" in it }
            fun notice() {
                VfsUtil.markDirtyAndRefresh(false, true, true, file("ignored"))
                settle()
            }
            pick(Base.Uncommitted)
            // The IDE only tells about new files in folders it has looked into.
            for (name in listOf("build", "kept")) assertNotEmpty(file("ignored/$name").children.toList())
            notice()
            val before = runs()
            assertTrue(before > 0)
            repeat(3) {
                repo.write("ignored/build/out$it.txt", "$it")
                repo.write("ignored/build/deep$it/out.txt", "$it")
                notice()
            }
            assertEquals(0, runs() - before)

            repo.write("ignored/kept/a.txt", "2 longer\n")
            notice()
            assertEquals(listOf("M ignored/kept/a.txt"), changes())
        }
    }

    fun `test opening an unchanged file reads nothing from Git`() {
        repo.commit("a", "same.txt", "1\n")
        register()
        withGitLog { log ->
            pick(Base.Uncommitted)
            fun reads() = log().count { "cat-file" in it && "same.txt" in it }
            val editor = open("same.txt")
            assertEquals(0, reads())
            edit(editor.document) { insertString(0, "0\n") }
            assertEquals("+1", shown(editor))
            assertTrue(reads() > 0)
        }
    }

    fun `test a large file that Git LFS keeps elsewhere has no old lines`() {
        repo.commit("a", "a.txt", "version https://git-lfs.github.com/spec/v1\noid sha256:${"0".repeat(64)}\nsize 12\n")
        repo.write("a.txt", "the real one\n")
        register()
        val editor = open("a.txt")
        pick(Base.Uncommitted)
        assertEquals(listOf("M a.txt"), changes())
        assertEquals(0, decorations(editor))
    }

    fun `test names with a line break or with accents as two characters`() {
        for (name in listOf("a\nb.txt", "cafe\u0301.txt")) repo.write(name, "1\n")
        repo.write("the\u0301.txt", "1\n")
        repo.commit("a")
        for (name in listOf("a\nb.txt", "cafe\u0301.txt")) repo.write(name, "2\n")
        register()
        pick(Base.Uncommitted)
        assertSize(2, changes())
        assertEquals("-1:1 +1", shown(open("a\nb.txt")))
        val accented = file(repo.path).children.single { it.name.startsWith("caf") }
        assertEquals("-1:1 +1", shown(open(accented)))
        assertNotNull(service.changes[accented.path])
        // Not on Git's list, so only the disk's form of the name is known.
        val unchanged = open(file(repo.path).children.single { it.name.startsWith("the") })
        edit(unchanged.document) { insertString(0, "0\n") }
        assertEquals("+1", shown(unchanged))
    }

    fun `test an edit keeps every highlight and old line that it doesn't touch`() {
        repo.commit("a", "a.txt", (1..20).joinToString("\n") { "line $it" })
        repo.write("a.txt", (1..20).joinToString("\n") { if (it % 5 == 0) "new $it" else "line $it" })
        register()
        val editor = open("a.txt")
        editor.settings.isCaretRowShown = false
        pick(Base.Uncommitted)
        fun highlights() = editor.markupModel.allHighlighters.toSet()
        fun ghosts() = editor.inlayModel.getBlockElementsInRange(0, editor.document.textLength, GhostRenderer::class.java).toSet()
        val highlights = highlights()
        val ghosts = ghosts()
        assertSize(4, ghosts)

        edit(editor.document) { insertString(0, "first\n") }
        assertEquals("+1 -6:line 5 ~6 -11:line 10 ~11 -16:line 15 ~16 -21:line 20 ~21", shown(editor))
        assertEmpty(highlights - highlights())
        assertEquals(ghosts, ghosts())

        // Now one in the middle changes back to what it was.
        val line = editor.document.text.indexOf("new 10")
        edit(editor.document) { replaceString(line, line + 3, "line") }
        assertEquals("+1 -6:line 5 ~6 -16:line 15 ~16 -21:line 20 ~21", shown(editor))
        assertSize(3, ghosts())
        assertTrue(ghosts.containsAll(ghosts()))
        assertTrue(highlights().containsAll(highlights.filter { it.isValid }))
    }

    fun `test undo and redo, before and after a save`() {
        repo.commit("a", "a.txt", "1\n2\n")
        register()
        val editor = open("a.txt")
        pick(Base.Uncommitted)
        val undo = UndoManager.getInstance(project)
        val textEditor = TextEditorProvider.getInstance().getTextEditor(editor)

        // Undone before the edit was compared with anything.
        WriteCommandAction.runWriteCommandAction(project) { editor.document.insertString(0, "0\n") }
        undo.undo(textEditor)
        settle()
        assertEquals("", shown(editor))
        assertEmpty(changes())

        edit(editor.document) { insertString(0, "0\n") }
        save(editor.document)
        waitUntil("the file is listed") { changes() == listOf("M a.txt") }
        undo.undo(textEditor)
        settle()
        assertEquals("", shown(editor))
        assertEmpty(changes())
        undo.redo(textEditor)
        settle()
        assertEquals("+1", shown(editor))
        assertEquals(listOf("M a.txt"), changes())
    }
}
