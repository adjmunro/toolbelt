package nz.adjmunro.toolbelt.diffbase

import com.intellij.openapi.util.io.NioFiles
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import git4idea.commands.GitCommand
import java.io.IOException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes

/**
 * A private copy of each root's index, in a temporary folder.
 *
 * When a file has a new time stamp and its old content, `git diff` writes that down in the index and takes
 * the lock to do so. A Git command of the user's at that moment fails. `GIT_OPTIONAL_LOCKS` doesn't stop it,
 * so `git diff` gets an index of its own to write to.
 *
 * A copy is kept until the real index changes, so a large one is not copied for every save, and what Git
 * learned about time stamps is not lost either. One thread at a time may use it.
 */
class GitIndexCopy : AutoCloseable {
    private class Copy(val source: Path, val target: Path) {
        var version: Any? = null
    }

    private val copies = HashMap<String, Copy>()
    private var folder: Path? = null

    /** An index to give to Git instead of the real one. It doesn't exist if the real one doesn't. */
    @RequiresBackgroundThread
    @Throws(IOException::class)
    fun of(git: GitCli): Path {
        val copy = copies[git.root.path]?.takeIf { Files.exists(it.source) } ?: locate(git)
        // Read before the copy is made. If the index changes in between, the next call copies it again.
        val version = version(copy.source)
        if (version == null) {
            Files.deleteIfExists(copy.target)
        } else if (version != copy.version || !Files.exists(copy.target)) {
            // Left behind if Git was stopped half-way.
            Files.deleteIfExists(copy.target.resolveSibling("${copy.target.fileName}.lock"))
            // Git takes entries as new as the index itself for uncertain, so the copy must not look newer.
            Files.copy(copy.source, copy.target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES)
        }
        copy.version = version
        return copy.target
    }

    private fun locate(git: GitCli): Copy {
        // A linked worktree and a submodule have theirs somewhere else.
        val path = git.read(GitCommand.REV_PARSE, "--git-path", "index")?.trim() ?: throw IOException("No index in ${git.root.path}")
        val folder = folder ?: Files.createTempDirectory("toolbelt-diffbase").also { folder = it }
        val target = copies[git.root.path]?.target ?: folder.resolve("index-${copies.size}")
        return Copy(Path.of(git.root.path).resolve(path), target).also { copies[git.root.path] = it }
    }

    private fun version(index: Path): Any? = try {
        Files.readAttributes(index, BasicFileAttributes::class.java).let { Triple(it.lastModifiedTime(), it.size(), it.fileKey()) }
    } catch (_: NoSuchFileException) {
        null
    }

    override fun close() {
        folder?.let(NioFiles::deleteRecursively)
        folder = null
        copies.clear()
    }
}
