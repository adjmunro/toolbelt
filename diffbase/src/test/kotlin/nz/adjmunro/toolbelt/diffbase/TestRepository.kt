package nz.adjmunro.toolbelt.diffbase

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.util.concurrent.TimeUnit

/** A real Git repository on disk, driven with the real `git`, cut off from the user's own configuration. */
class TestRepository(val path: Path) {
    init {
        Files.createDirectories(path)
        if (!Files.exists(path.resolve(".git"))) git("init", "--quiet", "--initial-branch=main")
    }

    fun git(vararg arguments: String): String = git(path, *arguments)

    fun write(file: String, text: String): Path {
        val target = path.resolve(file)
        Files.createDirectories(target.parent)
        return Files.writeString(target, text)
    }

    fun delete(file: String) = Files.delete(path.resolve(file))

    /** A new time stamp and the old content, which is what a checkout there and back leaves. */
    fun touch(file: String) {
        Files.setLastModifiedTime(path.resolve(file), FileTime.fromMillis(System.currentTimeMillis() + 5_000))
    }

    /** Commits everything on disk and returns the hash. */
    fun commit(message: String): String {
        git("add", "--all")
        git("commit", "--quiet", "--allow-empty", "-m", message)
        return head()
    }

    fun commit(message: String, file: String, text: String): String {
        write(file, text)
        return commit(message)
    }

    fun head(revision: String = "HEAD"): String = git("rev-parse", revision)

    companion object {
        fun git(directory: Path, vararg arguments: String): String = run(directory, false, *arguments)

        /** For commands that are meant to stop half-way, such as a rebase with a conflict. */
        fun gitThatFails(directory: Path, vararg arguments: String): String = run(directory, true, *arguments)

        private fun run(directory: Path, shouldFail: Boolean, vararg arguments: String): String {
            val process = ProcessBuilder("git", *arguments).directory(directory.toFile()).redirectErrorStream(true).apply {
                environment() += mapOf(
                    "GIT_CONFIG_GLOBAL" to "/dev/null",
                    "GIT_CONFIG_SYSTEM" to "/dev/null",
                    "GIT_AUTHOR_NAME" to "Test",
                    "GIT_AUTHOR_EMAIL" to "test@example.com",
                    "GIT_COMMITTER_NAME" to "Test",
                    "GIT_COMMITTER_EMAIL" to "test@example.com",
                    "GIT_EDITOR" to "true",
                )
            }.start()
            process.outputStream.close()
            val output = process.inputStream.bufferedReader().readText().trim()
            check(process.waitFor(30, TimeUnit.SECONDS)) { "git ${arguments.joinToString(" ")} hangs" }
            check((process.exitValue() != 0) == shouldFail) { "git ${arguments.joinToString(" ")}: $output" }
            return output
        }
    }
}
