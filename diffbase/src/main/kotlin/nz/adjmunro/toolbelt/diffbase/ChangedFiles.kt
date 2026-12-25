package nz.adjmunro.toolbelt.diffbase

import com.intellij.openapi.vcs.VcsException
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import git4idea.commands.GitCommand
import java.io.IOException
import java.nio.file.Path
import java.text.Normalizer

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
    fun load(git: GitCli, commit: String, copies: GitIndexCopy): List<ChangedFile> {
        val index = try {
            copies.of(git)
        } catch (e: IOException) {
            throw VcsException(e)
        }
        val diff = try {
            diff(git, index, commit, "-M", RENAME_LIMIT)
        } catch (_: VcsException) {
            // Finding renames takes file contents, and a partial clone may not have them all.
            diff(git, index, commit, "--no-renames")
        }
        val untracked = git.readOrThrow(GitCommand.LS_FILES, "-z", "--others", "--exclude-standard")
        return merge(parseDiff(diff), parseUntracked(untracked))
    }

    // Only a submodule's commit counts here. Its files belong to its own root.
    private fun diff(git: GitCli, index: Path, commit: String, vararg renames: String): String =
        git.diff(index, "--name-status", "-z", *renames, "--no-ext-diff", "--ignore-submodules=dirty", commit, "--")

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

    /**
     * Git compares every new file with every deleted one, so the time grows with the square of this. Beyond
     * it, only files that moved without an edit count as renamed, and the rest as deleted and new.
     */
    private const val RENAME_LIMIT = "-l400"
}

/**
 * A path to look files up by. macOS keeps the accents of a name the way they were typed, as one character or
 * as two, while Git always reports one.
 */
val String.composed: String get() = if (all { it.code < 128 }) this else Normalizer.normalize(this, Normalizer.Form.NFC)

/**
 * The changed files of all roots by absolute path, ready for the project tree. It never changes, so any
 * thread can ask it.
 */
class TreeChanges(files: List<Entry>) {
    data class Entry(val root: String, val commit: String, val file: ChangedFile) {
        val path: String = "$root/${file.path}".composed
    }

    private val byPath = files.associateBy { it.path }
    private val folders = HashSet<String>()

    val deleted: List<Entry> = files.filter { it.file.state == FileState.DELETED }

    val entries: Collection<Entry> get() = byPath.values

    init {
        for (file in files) {
            var folder = file.path.substringBeforeLast('/', "")
            while (folder.isNotEmpty() && folders.add(folder)) folder = folder.substringBeforeLast('/', "")
        }
    }

    operator fun get(path: String): Entry? = byPath[path.composed]

    fun hasChangesUnder(folder: String): Boolean = folder.composed in folders

    override fun equals(other: Any?): Boolean = other is TreeChanges && other.byPath == byPath

    override fun hashCode(): Int = byPath.hashCode()

    companion object {
        val NONE: TreeChanges = TreeChanges(emptyList())
    }
}
