package dev.toolbelt.diffbase

import com.intellij.openapi.project.Project
import com.intellij.openapi.vcs.VcsException
import com.intellij.openapi.vcs.impl.ContentRevisionCache
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import com.intellij.vcsUtil.VcsUtil
import git4idea.GitRevisionNumber
import git4idea.GitVcs
import git4idea.commands.Git
import git4idea.commands.GitBinaryHandler
import git4idea.commands.GitCommand
import git4idea.commands.GitCommandResult
import git4idea.commands.GitHandler
import git4idea.commands.GitLineHandler
import java.nio.file.Path

/** The few read-only Git commands this feature runs. Nothing here talks to a remote. */
class GitCli(private val project: Project, val root: VirtualFile) {
    /** The output, or null when Git exits with an error. */
    @RequiresBackgroundThread
    fun read(command: GitCommand, vararg arguments: String): String? {
        val result = run(command, arguments)
        return if (result.success()) result.output.joinToString("\n") else null
    }

    @RequiresBackgroundThread
    @Throws(VcsException::class)
    fun readOrThrow(command: GitCommand, vararg arguments: String): String {
        val result = run(command, arguments)
        result.throwOnError()
        return result.output.joinToString("\n")
    }

    /** `git diff` that reads and refreshes [index] instead of the repository's own. */
    @RequiresBackgroundThread
    @Throws(VcsException::class)
    fun diff(index: Path, vararg arguments: String): String {
        // With a split index, Git would put the shared half in the repository after all.
        val handler = GitLineHandler(project, root, GitCommand.DIFF, listOf("core.splitIndex=false"))
        handler.addCustomEnvironmentVariable("GIT_INDEX_FILE", index.toString())
        val result = run(handler, arguments)
        result.throwOnError()
        return result.output.joinToString("\n")
    }

    private fun run(command: GitCommand, arguments: Array<out String>) = run(GitLineHandler(project, root, command), arguments)

    private fun run(handler: GitLineHandler, arguments: Array<out String>): GitCommandResult {
        handler.setSilent(true)
        handler.setStdoutSuppressed(true)
        handler.setStderrSuppressed(true)
        handler.isEnableInteractiveCallbacks = false
        handler.stayOffline()
        handler.addParameters(*arguments)
        return Git.getInstance().runCommand(handler)
    }

    /** A partial clone would download what it lacks, and Git LFS the real files. */
    private fun GitHandler.stayOffline() {
        addCustomEnvironmentVariable("GIT_NO_LAZY_FETCH", "1")
        addCustomEnvironmentVariable("GIT_LFS_SKIP_SMUDGE", "1")
    }

    /** The full hash of the commit [revision] names, or null. */
    @RequiresBackgroundThread
    fun commit(revision: String): String? =
        read(GitCommand.REV_PARSE, "--verify", "--quiet", "--end-of-options", "$revision^{commit}")?.trim()?.ifEmpty { null }

    /** With several [others], the merge-base nearest to [commit], as if they had been merged together first. */
    @RequiresBackgroundThread
    fun mergeBase(commit: String, vararg others: String): String? =
        read(GitCommand.MERGE_BASE, commit, *others)?.lineSequence()?.firstOrNull()?.trim()?.ifEmpty { null }

    @RequiresBackgroundThread
    fun isAncestor(ancestor: String, descendant: String): Boolean =
        read(GitCommand.MERGE_BASE, "--is-ancestor", ancestor, descendant) != null

    /** The hash of a tree with nothing in it. Git knows it without having it stored. */
    @RequiresBackgroundThread
    fun emptyTree(): String =
        if (read(GitCommand.REV_PARSE, "--show-object-format")?.trim() == "sha256") EMPTY_TREE_SHA256 else EMPTY_TREE

    /**
     * The file as the platform's own diffs load it, .gitattributes included, through the platform's cache.
     * Null when [commit] has no such file, or it is not on this machine.
     */
    @RequiresBackgroundThread
    fun content(commit: String, path: String): ByteArray? {
        // The disk may have the accents of a name in another form than Git.
        return load(commit, path) ?: path.composed.takeIf { it != path }?.let { load(commit, it) }
    }

    private fun load(commit: String, path: String): ByteArray? = try {
        ContentRevisionCache.getOrLoadAsBytes(
            project,
            VcsUtil.getFilePath("${root.path}/$path", false),
            GitRevisionNumber(commit),
            GitVcs.getKey(),
            ContentRevisionCache.UniqueType.REPOSITORY_CONTENT,
        ) {
            // Not the platform's loader, which can't be told to stay offline.
            GitBinaryHandler(project, root, GitCommand.CAT_FILE).run {
                setSilent(true)
                stayOffline()
                addParameters("--textconv", "$commit:$path")
                run()
            }
        }
    } catch (_: VcsException) {
        null
    }

    companion object {
        const val EMPTY_TREE: String = "4b825dc642cb6eb9a060e54bf8d69288fbee4904"
        const val EMPTY_TREE_SHA256: String = "6ef19b41225c5369f1c104d45d8d85efa9b057b53b14b4b9b939dd74decc5321"
    }
}
