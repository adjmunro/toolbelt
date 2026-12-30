package nz.adjmunro.toolbelt.blame

import com.intellij.notification.Notification
import com.intellij.notification.Notifications
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.ComponentManagerEx
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorMouseHoverPopupManager
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vcs.ProjectLevelVcsManager
import com.intellij.openapi.vcs.VcsDirectoryMapping
import com.intellij.openapi.vcs.changes.ChangeListManager
import com.intellij.openapi.vcs.changes.ChangeListManagerImpl
import com.intellij.openapi.vcs.changes.VcsDirtyScopeManager
import com.intellij.openapi.vcs.impl.LineStatusTrackerManager
import com.intellij.openapi.vcs.impl.ProjectLevelVcsManagerImpl
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess
import com.intellij.platform.util.coroutines.childScope
import com.intellij.testFramework.HeavyPlatformTestCase
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.replaceService
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.vfs.AsyncVfsEventsPostProcessorImpl
import git4idea.config.GitVcsApplicationSettings
import git4idea.repo.GitRepositoryManager
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.io.path.readLines
import kotlin.io.path.readText
import kotlin.io.path.writeText
import nz.adjmunro.toolbelt.core.ToolbeltSettings
import nz.adjmunro.toolbelt.core.testing.settleProjectSystem

/**
 * A project whose root is a real Git repository in a temporary folder. The IDE is told to use a small wrapper
 * around the real git that writes down each command, so tests can count them.
 */
abstract class GitBlameTestCase : HeavyPlatformTestCase() {
    protected lateinit var repo: Path
    private lateinit var gitLog: Path
    private lateinit var wrapper: Path
    private lateinit var gate: Path
    private lateinit var editors: FileEditorManagerImpl
    private val notifications = mutableListOf<Notification>()

    override fun runInDispatchThread() = false

    override fun setUp() {
        super.setUp()
        settleProjectSystem(project)
        val temp = Files.createTempDirectory("toolbelt-blame").toRealPath()
        VfsRootAccess.allowRootAccess(testRootDisposable, temp.toString())
        repo = Files.createDirectory(temp.resolve("repo"))
        gitLog = Files.createFile(temp.resolve("git.log"))
        wrapper = temp.resolve("git")
        gate = temp.resolve("gate")
        repairGitBlame()
        wrapper.toFile().setExecutable(true)
        GitVcsApplicationSettings.getInstance().setPathToGit(wrapper.toString())

        project.messageBus.connect(testRootDisposable).subscribe(Notifications.TOPIC, object : Notifications {
            override fun notify(notification: Notification) {
                notifications += notification
            }
        })
        // Tests get a stand-in by default, whose editors are not main editors.
        editors = FileEditorManagerImpl(project, (project as ComponentManagerEx).getCoroutineScope().childScope("editors"))
        project.replaceService(FileEditorManager::class.java, editors, testRootDisposable)

        project.service<BlameController>().start()
        git("init", "-q", "-b", "main")
    }

    override fun initApplication() {
        super.initApplication()
        // The IDE creates this on demand, and the leak check then blames the test for its caret listener.
        EditorMouseHoverPopupManager.getInstance()
    }

    override fun tearDown() {
        // The platform clears the fields of a test during its own tear-down.
        val temp = if (::repo.isInitialized) repo.parent else null
        try {
            releaseGitBlame()
            runInEdtAndWait {
                editors.closeAllFiles()
                Disposer.dispose(editors)
            }
            ToolbeltSettings.getInstance().setEnabled(BlameFeature.id, true)
            BlameSettings.getInstance().change { BlameSettings.Data() }
            GitVcsApplicationSettings.getInstance().setPathToGit(null)
            (ChangeListManager.getInstance(project) as ChangeListManagerImpl).waitEverythingDoneAndStopInTestMode()
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            runInEdtAndWait { super.tearDown() }
            temp?.toFile()?.deleteRecursively()
        }
    }

    // Git, outside the IDE.

    protected fun git(vararg args: String, dir: Path = repo, author: String = "Ada", date: Instant = Instant.now()): String {
        val process = ProcessBuilder("git", "-c", "protocol.file.allow=always", *args).directory(dir.toFile()).redirectErrorStream(true)
        process.environment() += mapOf(
            "GIT_CONFIG_GLOBAL" to "/dev/null",
            "GIT_CONFIG_NOSYSTEM" to "1",
            "GIT_AUTHOR_NAME" to author,
            "GIT_AUTHOR_EMAIL" to "$author@example.com",
            "GIT_COMMITTER_NAME" to author,
            "GIT_COMMITTER_EMAIL" to "$author@example.com",
            "GIT_AUTHOR_DATE" to date.toString(),
            "GIT_COMMITTER_DATE" to date.toString(),
        )
        val started = process.start()
        val output = started.inputStream.bufferedReader().readText()
        check(started.waitFor() == 0) { "git ${args.joinToString(" ")} failed: $output" }
        return output.trim()
    }

    protected fun write(name: String, text: String, dir: Path = repo) {
        val path = dir.resolve(name)
        Files.createDirectories(path.parent)
        path.writeText(text)
    }

    /** Commits everything and returns the hash. */
    protected fun commit(message: String, author: String = "Ada", daysAgo: Long = 0, dir: Path = repo): String {
        val date = Instant.now().minus(daysAgo, ChronoUnit.DAYS)
        git("add", "-A", dir = dir)
        git("commit", "-q", "-m", message, dir = dir, author = author, date = date)
        return git("rev-parse", "HEAD", dir = dir)
    }

    protected fun blameRuns(): Int = gitLog.readLines().count { " blame " in it }

    // The IDE.

    /** Maps the repositories and lets the IDE catch up with what is on disk. */
    protected fun openProject(vararg roots: Path = arrayOf(repo)) {
        val vcs = ProjectLevelVcsManager.getInstance(project) as ProjectLevelVcsManagerImpl
        vcs.waitForInitialized()
        roots.forEach { VfsUtil.markDirtyAndRefresh(false, true, true, file(it)) }
        vcs.setDirectoryMappings(roots.map { VcsDirectoryMapping(it.toString(), "Git") })
        // The IDE finds repositories in the background. Until then every file looks as if it had no blame.
        val expected = roots.filter { Files.exists(it.resolve(".git")) }.map { it.toString() }.toSet()
        waitFor("repositories in the IDE", expected) {
            GitRepositoryManager.getInstance(project).repositories.map { it.root.path }.toSet()
        }
        syncWithDisk()
    }

    /** What the IDE does by itself when its file watcher reports a change. */
    protected fun syncWithDisk() {
        VfsUtil.markDirtyAndRefresh(false, true, true, file(repo))
        VcsDirtyScopeManager.getInstance(project).markEverythingDirty()
        AsyncVfsEventsPostProcessorImpl.waitEventsProcessed()
        for (repository in GitRepositoryManager.getInstance(project).repositories) {
            // HEAD is not a revision before the first commit.
            val head = runCatching { git("rev-parse", "--verify", "HEAD", dir = Path.of(repository.root.path)) }.getOrNull()
            waitFor("HEAD in the IDE", head) { repository.currentRevision }
        }
        // Until this is done, a file that was added or changed still counts as unchanged.
        (ChangeListManager.getInstance(project) as ChangeListManagerImpl).waitUntilRefreshed()
    }

    protected fun file(path: Path): VirtualFile =
        checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)) { path }

    protected fun open(name: String, line: Int = 0, dir: Path = repo): Editor = runInEdtAndGet {
        val editor = FileEditorManager.getInstance(project).openTextEditor(OpenFileDescriptor(project, file(dir.resolve(name)), line, 0), true)
        checkNotNull(editor) { "no editor for $name" }
    }

    protected fun Editor.moveTo(line: Int) = runInEdtAndWait { caretModel.moveToOffset(document.getLineStartOffset(line)) }

    protected fun Editor.edit(change: (text: StringBuilder) -> Unit) = runInEdtAndWait {
        val text = StringBuilder(document.text).also(change)
        WriteCommandAction.runWriteCommandAction(project) { document.setText(text) }
    }

    protected fun Editor.type(offset: Int, text: String) = runInEdtAndWait {
        WriteCommandAction.runWriteCommandAction(project) { document.insertString(offset, text) }
    }

    protected fun save() = runInEdtAndWait { FileDocumentManager.getInstance().saveAllDocuments() }

    protected fun Editor.blameInlays(): List<Inlay<out BlameInlayRenderer>> = runInEdtAndGet {
        inlayModel.getAfterLineEndElementsInRange(0, document.textLength, BlameInlayRenderer::class.java)
    }

    protected fun Editor.inlineBlame(): String? = blameInlays().also { assertTrue("more than one inlay", it.size <= 1) }.firstOrNull()?.renderer?.text

    protected fun statusText(): String? = project.service<BlameController>().shown.value?.text

    protected fun shownBlame(): LineBlame? = project.service<BlameController>().shown.value?.blame

    protected fun presentation(actionId: String, editor: Editor): Presentation = runInEdtAndGet {
        event(actionId, editor).also { ActionManager.getInstance().getAction(actionId).update(it) }.presentation
    }

    protected fun copyRefPresentation(editor: Editor) = presentation("nz.adjmunro.toolbelt.blame.CopyCommitRef", editor)

    protected fun perform(actionId: String, editor: Editor) =
        ActionManager.getInstance().getAction(actionId).actionPerformed(event(actionId, editor))

    private fun event(actionId: String, editor: Editor): AnActionEvent {
        val context = SimpleDataContext.builder().add(CommonDataKeys.PROJECT, project).add(CommonDataKeys.EDITOR, editor).build()
        return TestActionEvent.createTestEvent(ActionManager.getInstance().getAction(actionId), context)
    }

    protected fun Editor.waitForText(expected: String) = waitFor("document", expected) { runInEdtAndGet { document.text } }

    /** Makes `git blame` fail inside the IDE. Everything else still works. */
    protected fun breakGitBlame() = onGitBlame("echo 'fatal: broken' >&2; exit 128")

    /** Makes `git blame` wait inside the IDE until [releaseGitBlame]. */
    protected fun holdGitBlame() = onGitBlame("while [ ! -e '$gate' ]; do sleep 0.02; done")

    protected fun releaseGitBlame() {
        if (!Files.exists(gate)) Files.createFile(gate)
    }

    protected fun repairGitBlame() = wrapper.writeText(PLAIN_GIT.replace("LOG", gitLog.toString()))

    /** Goes through the whole update now, on the EDT, instead of after the caret's pause. */
    protected fun refreshNow() = runInEdtAndWait {
        BlameSettings.getInstance().change { it.copy(maxMessageLength = it.maxMessageLength + 1) }
    }

    private fun onGitBlame(command: String) =
        wrapper.writeText(wrapper.readText().replace("exec git", "case \" $* \" in *' blame '*) $command;; esac\nexec git"))

    protected fun waitForBlame(editor: Editor, expected: String?) = waitFor("inline blame", expected) { editor.inlineBlame() }

    protected fun <T> waitFor(what: String, expected: T, actual: () -> T) {
        val deadline = System.nanoTime() + 15_000_000_000
        while (actual() != expected && System.nanoTime() < deadline) Thread.sleep(20)
        assertEquals(what, expected, actual())
    }

    /** Waits until no more changes can come, so that a wrong text would have appeared. */
    protected fun letEverythingSettle() {
        // Twice, because each of these can set off one before it.
        repeat(2) {
            AsyncVfsEventsPostProcessorImpl.waitEventsProcessed()
            (ChangeListManager.getInstance(project) as ChangeListManagerImpl).waitUntilRefreshed()
            LineStatusTrackerManager.getInstanceImpl(project).waitUntilBaseContentsLoaded()
            runInEdtAndWait { }
            waitFor("blame still pending", false) { project.service<BlameController>().isPending }
        }
    }

    protected fun assertNoNotifications() = assertEmpty(notifications.map { "${it.title}: ${it.content}" })

    private companion object {
        const val PLAIN_GIT = "#!/bin/sh\necho \" \$* \" >> 'LOG'\nexec git \"\$@\"\n"
    }
}
