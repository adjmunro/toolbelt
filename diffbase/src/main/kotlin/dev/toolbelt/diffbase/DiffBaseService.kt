package dev.toolbelt.diffbase

import com.intellij.dvcs.repo.Repository
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.startup.ProjectActivity
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.messages.Topic
import dev.toolbelt.core.FeatureToggleListener
import git4idea.commands.GitCommand
import git4idea.repo.GitRepository
import git4idea.repo.GitRepositoryManager
import java.nio.file.Path
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Told on the EDT when the base, its commit or the list of changed files changes. */
fun interface DiffBaseListener {
    fun diffBaseChanged()

    companion object {
        @JvmField
        @Topic.ProjectLevel
        val TOPIC: Topic<DiffBaseListener> = Topic(DiffBaseListener::class.java, Topic.BroadcastDirection.NONE)
    }
}

/** What one Git root is compared with. [resolution] is null until it is known. */
data class RootStatus(val base: Base, val resolution: Resolution?, val isPaused: Boolean, val changedFiles: Int)

/**
 * Switches the feature on and off for a project and answers what is shown now. All the work is in
 * [DiffBaseSession], which only exists while some branch has a base, so that off costs nothing.
 */
@Service(Service.Level.PROJECT)
class DiffBaseService(private val project: Project, val scope: CoroutineScope) : Disposable {
    @Volatile
    private var session: DiffBaseSession? = null

    val changes: TreeChanges get() = session?.changes ?: TreeChanges.NONE

    /** False while something is still being worked out. */
    val isSettled: Boolean get() = session?.isSettled ?: true

    val isRunning: Boolean get() = session != null

    fun status(repository: GitRepository): RootStatus? = session?.status(repository.root.path)

    /** True when [file] is in a root that has a base in use. */
    fun isComparing(file: VirtualFile): Boolean = session?.isComparing(file) == true

    fun differences(editor: Editor): List<Difference> = session?.differences(editor).orEmpty()

    /** Compares the current branch of [repository] with [base] from now on, or stops when it is null. */
    @RequiresEdt
    fun pick(repository: GitRepository, base: Base?) {
        val store = DiffBaseStore.getInstance(project)
        val root = repository.root.path
        if (base == null) store.turnOff(root, repository.currentBranchName) else store.turnOn(root, repository.currentBranchName, base)
        startOrStop()
        session?.basePicked(repository)
    }

    /** Off, or back to the last base this branch had. The first time, that is the uncommitted changes. */
    @RequiresEdt
    fun toggle(repository: GitRepository) {
        val store = DiffBaseStore.getInstance(project)
        val root = repository.root.path
        val branch = repository.currentBranchName
        pick(repository, if (store.active(root, branch) != null) null else store.last(root, branch) ?: Base.Uncommitted)
    }

    @RequiresEdt
    fun startOrStop() {
        val wanted = DiffBaseFeature.isEnabled && !project.isDisposed && DiffBaseStore.getInstance(project).hasActiveBase
        val current = session
        if (wanted && current == null) {
            session = DiffBaseSession(project, scope).also { Disposer.register(this, it) }
        } else if (!wanted && current != null) {
            session = null
            Disposer.dispose(current)
            showEverywhere()
        }
    }

    fun settingsChanged() {
        session?.settingsChanged()
    }

    /** The root the user is working in: the one with the file in front, or else the project's own. */
    fun currentRepository(): GitRepository? {
        val manager = GitRepositoryManager.getInstance(project)
        val repositories = manager.repositories
        if (repositories.size < 2) return repositories.firstOrNull()
        val file = FileEditorManager.getInstance(project).selectedFiles.firstOrNull()
        return file?.let(manager::getRepositoryForFileQuick)
            ?: repositories.find { it.root.path == project.basePath }
            ?: repositories.first()
    }

    /** The commit a user typed, or null if [revision] names none. */
    suspend fun findCommit(repository: GitRepository, revision: String): Base.Commit? = withContext(Dispatchers.IO) {
        val git = GitCli(project, repository.root)
        val hash = git.commit(revision) ?: return@withContext null
        val subject = git.read(GitCommand.LOG, "-1", "--no-show-signature", "--format=%s", hash, "--").orEmpty().trim()
        Base.Commit(hash, subject)
    }

    suspend fun findParent(repository: GitRepository): BaseResolver.Parent? = withContext(Dispatchers.IO) {
        BaseResolver(GitCli(project, repository.root), repository.commonDir, repository.rebasedTip ?: "HEAD").parent(repository.currentBranchName)
    }

    /** Lets the tree and the widget catch up. */
    fun showEverywhere() {
        if (project.isDisposed) return
        ProjectTree.refresh(project)
        project.messageBus.syncPublisher(DiffBaseListener.TOPIC).diffBaseChanged()
    }

    override fun dispose() {
        session = null
    }

    companion object {
        fun getInstance(project: Project): DiffBaseService = project.service()

        /** Null when nothing in [project] has needed it yet, which the tree asks for every node. */
        fun ifActive(project: Project): DiffBaseService? =
            if (project.isDisposed) null else project.serviceIfCreated<DiffBaseService>()?.takeIf { it.isRunning }
    }
}

/** Where Git keeps what all worktrees of a repository share, such as branches. */
val GitRepository.commonDir: Path get() = repositoryFiles.refsHeadsFile.toPath().parent.parent

/** What is being rebased, as Git had it before the start, or null when nothing is. */
val GitRepository.rebasedTip: String?
    get() {
        if (state != Repository.State.REBASING) return null
        currentBranchName?.let { return Base.LOCAL_PREFIX + it }
        val folders = listOf(repositoryFiles.rebaseMergeDir, repositoryFiles.rebaseApplyDir)
        return folders.map { it.resolve("orig-head") }.find { it.isFile }?.readText()?.trim()
    }

/** Brings back the base that was in use when the project was closed. */
class DiffBaseStartup : ProjectActivity {
    override suspend fun execute(project: Project) {
        if (!DiffBaseFeature.isEnabled || !DiffBaseStore.getInstance(project).hasActiveBase) return
        withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) {
            DiffBaseService.getInstance(project).startOrStop()
        }
    }
}

class DiffBaseSwitchListener : FeatureToggleListener {
    override fun featureToggled(featureId: String, enabled: Boolean) {
        if (featureId != DiffBaseFeature.id) return
        for (project in ProjectManager.getInstance().openProjects) {
            val service = DiffBaseService.getInstance(project)
            service.scope.launch(Dispatchers.EDT + ModalityState.any().asContextElement()) {
                service.startOrStop()
                DiffBaseWidgetFactory.update(project)
            }
        }
    }
}
