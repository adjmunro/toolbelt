package dev.toolbelt.diffbase

import com.intellij.openapi.project.Project
import com.intellij.openapi.vcs.VcsException
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import com.intellij.vcsUtil.VcsUtil
import git4idea.GitRevisionNumber
import git4idea.GitVcs
import git4idea.commands.Git
import git4idea.commands.GitCommand
import git4idea.commands.GitLineHandler
import git4idea.util.GitFileUtils
import com.intellij.openapi.vcs.impl.ContentRevisionCache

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

    private fun run(command: GitCommand, arguments: Array<out String>) =
        Git.getInstance().runCommand(
            GitLineHandler(project, root, command).apply {
                setSilent(true)
                setStdoutSuppressed(true)
                setStderrSuppressed(true)
                isEnableInteractiveCallbacks = false
                addParameters(*arguments)
            },
        )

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

    /**
     * The file as the platform's own diffs load it, .gitattributes included, through the platform's cache.
     * Null when [commit] has no such file.
     */
    @RequiresBackgroundThread
    fun content(commit: String, path: String): ByteArray? = try {
        ContentRevisionCache.getOrLoadAsBytes(
            project,
            VcsUtil.getFilePath("${root.path}/$path", false),
            GitRevisionNumber(commit),
            GitVcs.getKey(),
            ContentRevisionCache.UniqueType.REPOSITORY_CONTENT,
        ) { GitFileUtils.getFileContent(project, root, commit, path) }
    } catch (_: VcsException) {
        null
    }

    companion object {
        /** Every SHA-1 repository has this tree, stored or not. It is the base of a repository without commits. */
        const val EMPTY_TREE: String = "4b825dc642cb6eb9a060e54bf8d69288fbee4904"
    }
}
