package nz.adjmunro.toolbelt.diffbase

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.editor.EditorMouseHoverPopupManager
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.vcs.ProjectLevelVcsManager
import com.intellij.openapi.vcs.VcsDirectoryMapping
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.HeavyPlatformTestCase
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.TestApplicationManager
import com.intellij.vfs.AsyncVfsEventsPostProcessorImpl
import git4idea.GitVcs
import git4idea.config.GitVcsApplicationSettings
import git4idea.repo.GitRepository
import git4idea.repo.GitRepositoryManager
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import nz.adjmunro.toolbelt.core.ToolbeltSettings
import nz.adjmunro.toolbelt.core.testing.settleProjectSystem

/** A project whose folder is a real Git repository with one commit. */
abstract class GitTestCase : HeavyPlatformTestCase() {
    protected lateinit var repo: TestRepository
    private val opened = ArrayList<Editor>()

    protected val service: DiffBaseService get() = DiffBaseService.getInstance(project)
    protected val store: DiffBaseStore get() = DiffBaseStore.getInstance(project)

    override fun setUp() {
        // It adds listeners when it is first used, which looks like a leak to whichever test comes first.
        TestApplicationManager.getInstance()
        EditorMouseHoverPopupManager.getInstance()
        super.setUp()
        settleProjectSystem(project)
        repo = TestRepository(Files.createDirectories(Path.of(project.basePath!!)).toRealPath())
        repo.write(".gitignore", "*.iml\n.idea/\nignored/\n")
        repo.commit("Initial")
    }

    override fun tearDown() {
        try {
            DiffBaseSettings.getInstance().update(DiffBaseSettings.Data())
            store.loadState(DiffBaseStore.Data())
            service.startOrStop()
            opened.forEach(EditorFactory.getInstance()::releaseEditor)
            FileEditorManager.getInstance(project).let { manager -> manager.openFiles.forEach(manager::closeFile) }
            FileDocumentManager.getInstance().let { manager -> manager.unsavedDocuments.forEach(manager::reloadFromDisk) }
            ProjectLevelVcsManager.getInstance(project).setDirectoryMappings(emptyList())
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    /** Tells the IDE about the Git roots, as the project's settings would. */
    protected fun register(vararg roots: TestRepository = arrayOf(repo)): List<GitRepository> {
        val folders = roots.map { file(it.path) }
        ProjectLevelVcsManager.getInstance(project).setDirectoryMappings(folders.map { VcsDirectoryMapping(it.path, GitVcs.NAME) })
        return inBackground {
            // The news of a new repository would make a session look again, in the middle of a test that counts its commands.
            folders.map { GitRepositoryManager.getInstance(project).getRepositoryForRoot(it)!! }.also { waitForGitNews() }
        }
    }

    protected val repository: GitRepository get() = GitRepositoryManager.getInstance(project).repositories.first()

    /** What the IDE does by itself a moment after files or refs changed outside of it. */
    protected fun refresh() {
        VfsUtil.markDirtyAndRefresh(false, true, true, *GitRepositoryManager.getInstance(project).repositories.map { it.root }.toTypedArray())
        inBackground {
            // The IDE updates the repository for these events on another thread. Whoever is second sees no change
            // and has nothing to tell, so that thread has to be done first.
            AsyncVfsEventsPostProcessorImpl.waitEventsProcessed()
            GitRepositoryManager.getInstance(project).repositories.forEach { it.update() }
            waitForGitNews()
        }
        settle()
    }

    /** An update only queues GIT_REPO_CHANGE for another thread. The queue runs in order, and nothing public waits for it. */
    private fun waitForGitNews() {
        val queue = GitRepositoryManager::class.java.getDeclaredField("myUpdateExecutor").apply { isAccessible = true }
        (queue.get(GitRepositoryManager.getInstance(project)) as ExecutorService).submit {}.get()
    }

    protected fun pick(base: Base?, on: GitRepository = repository) {
        service.pick(on, base)
        settle()
    }

    protected fun settle() = waitUntil("the changes are worked out") { service.isSettled }

    protected fun waitUntil(what: String, condition: () -> Boolean) {
        // Twice in a row, since an event can be under way between two threads.
        PlatformTestUtil.waitWithEventsDispatching("Waited too long until $what", {
            condition() && run {
                PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
                condition()
            }
        }, 30)
    }

    protected fun <T> inBackground(action: () -> T): T {
        val future = ApplicationManager.getApplication().executeOnPooledThread(Callable(action))
        waitUntil("the background task is done") { future.isDone }
        return future.get()
    }

    protected fun file(path: Path): VirtualFile =
        checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)) { "$path does not exist" }

    protected fun file(path: String): VirtualFile = file(repo.path.resolve(path))

    protected fun open(path: String): Editor = open(file(path))

    /** The editors of the test IDE have no kind, so this makes one the way the real IDE does. */
    protected fun open(file: VirtualFile): Editor {
        FileEditorManager.getInstance(project).openFile(file, true)
        val document = FileDocumentManager.getInstance().getDocument(file)!!
        val editor = EditorFactory.getInstance().createEditor(document, project, file, false, EditorKind.MAIN_EDITOR)
        opened += editor
        settle()
        return editor
    }

    /** Runs [test] with a `git` that notes every command. [before] is shell code to run first, with the command in `$*`. */
    protected fun withGitLog(before: String = "", test: (log: () -> List<String>) -> Unit) {
        val folder = Files.createTempDirectory("git-log")
        val log = Files.createFile(folder.resolve("log"))
        val script = Files.writeString(folder.resolve("git"), "#!/bin/sh\necho \"$*\" >> '$log'\n$before\nexec git \"$@\"\n")
        script.toFile().setExecutable(true)
        GitVcsApplicationSettings.getInstance().setPathToGit(script.toString())
        try {
            test { Files.readAllLines(log) }
        } finally {
            GitVcsApplicationSettings.getInstance().setPathToGit(null)
        }
    }

    /** Edits the document without saving it. */
    protected fun edit(document: Document, change: Document.() -> Unit) {
        WriteCommandAction.runWriteCommandAction(project) { document.change() }
        settle()
    }

    protected fun save(document: Document) {
        WriteAction.run<Throwable> { FileDocumentManager.getInstance().saveDocument(document) }
        settle()
    }

    /** Changed files as `M path`, `A path` and `D path`, relative to the main repository. */
    protected fun changes(): List<String> = service.changes.entries.map { entry ->
        val letter = when (entry.file.state) {
            FileState.ADDED -> "A"
            FileState.CHANGED -> "M"
            FileState.DELETED -> "D"
        }
        "$letter ${entry.path.removePrefix("${file(repo.path).path}/")}"
    }.sorted()

    protected fun switchFeature(on: Boolean) {
        ToolbeltSettings.getInstance().setEnabled(DiffBaseFeature.id, on)
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        settle()
    }
}
