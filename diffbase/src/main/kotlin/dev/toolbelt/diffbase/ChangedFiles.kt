package dev.toolbelt.diffbase

import com.intellij.openapi.vcs.VcsException
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import git4idea.commands.GitCommand

enum class FileState { ADDED, CHANGED, DELETED }

/** [path] is relative to the Git root. [basePath] is where the base has the file, or null if it has none. */
data class ChangedFile(val path: String, val state: FileState, val basePath: String?)

object ChangedFiles {
    /**
     * Every file on disk that differs from [commit], untracked files included. Ignored files are not.
     * An index lock or a repository in the middle of an operation can make this throw.
     */
    @RequiresBackgroundThread
    @Throws(VcsException::class)
    fun load(git: GitCli, commit: String): List<ChangedFile> {
        // Only a submodule's commit counts here. Its files belong to its own root.
        val diff = git.readOrThrow(
            GitCommand.DIFF, "--name-status", "-z", "-M", "--no-ext-diff", "--ignore-submodules=dirty", commit, "--",
        )
        val untracked = git.readOrThrow(GitCommand.LS_FILES, "-z", "--others", "--exclude-standard")
        return merge(parseDiff(diff), parseUntracked(untracked))
    }

    /** `M`, `A`, `D`, `T` and `U` are followed by one path, `R100` and `C75` by the old path and the new one. */
    fun parseDiff(output: String): List<ChangedFile> {
        val tokens = output.split('\u0000').iterator()
        val files = ArrayList<ChangedFile>()
        while (tokens.hasNext()) {
            val status = tokens.next().trim()
            if (status.isEmpty() || !tokens.hasNext()) continue
            val path = tokens.next()
            files += when (status[0]) {
                'A' -> ChangedFile(path, FileState.ADDED, null)
                'D' -> ChangedFile(path, FileState.DELETED, path)
                'R' -> ChangedFile(tokens.next(), FileState.CHANGED, path)
                'C' -> ChangedFile(tokens.next(), FileState.ADDED, null)
                else -> ChangedFile(path, FileState.CHANGED, path)
            }
        }
        return files
    }

    /** A nested repository is listed as a folder. It is a root of its own. */
    private fun parseUntracked(output: String): List<String> =
        output.split('\u0000').filter { it.isNotEmpty() && !it.endsWith('/') }

    /** A file removed from the index but still on disk is in both lists. During a merge a file is listed twice. */
    private fun merge(tracked: List<ChangedFile>, untracked: List<String>): List<ChangedFile> {
        val files = LinkedHashMap<String, ChangedFile>()
        for (file in tracked) files[file.path] = file
        for (path in untracked) {
            files[path] = if (files[path]?.state == FileState.DELETED) ChangedFile(path, FileState.CHANGED, path)
            else ChangedFile(path, FileState.ADDED, null)
        }
        return files.values.toList()
    }
}

/**
 * The changed files of all roots by absolute path, ready for the project tree. It never changes, so any
 * thread can ask it.
 */
class TreeChanges(files: List<Entry>) {
    data class Entry(val root: String, val commit: String, val file: ChangedFile) {
        val path: String get() = "$root/${file.path}"
    }

    private val byPath = files.associateBy { it.path }
    private val folders = HashSet<String>()

    val deleted: List<Entry> = files.filter { it.file.state == FileState.DELETED }

    val size: Int get() = byPath.size

    /** Changed files that still exist, in the order they appear in a sorted tree. */
    val existing: List<String> = files.filter { it.file.state != FileState.DELETED }.map { it.path }.sorted()

    init {
        for (file in files) {
            var folder = file.path.substringBeforeLast('/', "")
            while (folder.isNotEmpty() && folders.add(folder)) folder = folder.substringBeforeLast('/', "")
        }
    }

    operator fun get(path: String): Entry? = byPath[path]

    fun hasChangesUnder(folder: String): Boolean = folder in folders

    override fun equals(other: Any?): Boolean = other is TreeChanges && other.byPath == byPath

    override fun hashCode(): Int = byPath.hashCode()

    companion object {
        val NONE: TreeChanges = TreeChanges(emptyList())
    }
}
