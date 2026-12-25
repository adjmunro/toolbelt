package nz.adjmunro.toolbelt.diffbase

import java.nio.file.Files
import java.nio.file.Path

/** The list of changed files, from real Git output. */
class ChangedFilesTest : GitTestCase() {
    private fun git(repo: TestRepository = this.repo) = GitCli(project, file(repo.path))

    private fun load(commit: String, repo: TestRepository = this.repo): List<String> = inBackground {
        GitIndexCopy().use { copies -> ChangedFiles.load(git(repo), commit, copies) }
    }.map { file -> "${file.state} ${file.path}" + (file.basePath?.takeIf { it != file.path }?.let { " from $it" } ?: "") }.sorted()

    fun `test every kind of change since a commit, committed or not`() {
        repo.write("changed.txt", "1")
        repo.write("deleted.txt", "deleted")
        repo.write("staged.txt", "staged")
        repo.write("dir/old name.txt", "a long enough text\nto be found again\n")
        val base = repo.commit("base")

        repo.commit("work", "changed.txt", "2")
        repo.git("mv", "dir/old name.txt", "dir/żółw \"new\".txt")
        repo.git("rm", "--quiet", "staged.txt")
        repo.delete("deleted.txt")
        repo.write("untracked/a.txt", "1")
        repo.write("ignored/a.txt", "1")
        repo.write("added.txt", "1")
        repo.git("add", "added.txt")

        assertEquals(
            listOf(
                "ADDED added.txt",
                "ADDED untracked/a.txt",
                "CHANGED changed.txt",
                "CHANGED dir/żółw \"new\".txt from dir/old name.txt",
                "DELETED deleted.txt",
                "DELETED staged.txt",
            ),
            load(base),
        )
    }

    fun `test a file only removed from the index is not deleted`() {
        val base = repo.commit("base", "a.txt", "1")
        repo.git("rm", "--quiet", "--cached", "a.txt")
        assertEquals(listOf("CHANGED a.txt"), load(base))
    }

    fun `test a file with a conflict is listed once`() {
        repo.commit("base", "a.txt", "1")
        repo.git("switch", "--quiet", "-c", "other")
        repo.commit("other", "a.txt", "2")
        repo.git("switch", "--quiet", "main")
        val head = repo.commit("main", "a.txt", "3")
        TestRepository.gitThatFails(repo.path, "merge", "other")
        assertEquals(listOf("CHANGED a.txt"), load(head))
    }

    fun `test everything is new in a repository without commits`() {
        assertEquals(listOf("ADDED .gitignore"), load(GitCli.EMPTY_TREE))
    }

    fun `test the user's diff settings don't change the format`() {
        val base = repo.commit("base", "a.txt", "1\n2\n3\n4\n")
        repo.git("config", "diff.renames", "false")
        repo.git("config", "diff.noprefix", "true")
        repo.git("config", "diff.external", "false")
        repo.git("config", "color.ui", "always")
        repo.git("config", "diff.relative", "true")
        repo.git("mv", "a.txt", "b.txt")
        assertEquals(listOf("CHANGED b.txt from a.txt"), load(base))
    }

    fun `test the lookup knows folders above a change and only those`() {
        val changes = TreeChanges(
            listOf(
                TreeChanges.Entry("/repo", "c", ChangedFile("a/b/c.txt", FileState.CHANGED, "a/b/c.txt")),
                TreeChanges.Entry("/repo", "c", ChangedFile("x/y.txt", FileState.DELETED, "x/y.txt")),
            ),
        )
        for (folder in listOf("/repo", "/repo/a", "/repo/a/b", "/repo/x")) assertTrue(folder, changes.hasChangesUnder(folder))
        for (folder in listOf("/repo/a/b/c.txt", "/repo/a/bb", "/repository")) assertFalse(folder, changes.hasChangesUnder(folder))
        assertEquals(listOf("/repo/x/y.txt"), changes.deleted.map { it.path })
    }

    /** Every file of the repository with its time stamp and size. Listing must not even take a lock. */
    private fun snapshot(folder: Path): Map<String, String> = Files.walk(folder).use { paths ->
        paths.toList().associate {
            // Every command that reads the shared half of a split index marks it as still in use. That takes no lock.
            val time = if ("sharedindex" in "$it") null else Files.getLastModifiedTime(it)
            "$it" to "$time ${Files.size(it)}"
        }
    }

    private fun assertOnlyReads(commit: String, repo: TestRepository) {
        repo.touch("a.txt")
        val shared = repo.path.resolve(repo.git("rev-parse", "--git-common-dir")).normalize()
        val before = snapshot(shared)
        assertEmpty(load(commit, repo))
        inBackground { BaseResolver(git(repo), shared).resolve(Base.StackParent, "main") }
        inBackground { git(repo).content(commit, "a.txt") }
        val after = snapshot(shared)
        assertEquals("${after.entries - before.entries}", before, after)
    }

    fun `test nothing in the repository is written, not even the index`() {
        assertOnlyReads(repo.commit("a", "a.txt", "1\n"), repo)
    }

    fun `test a split index is left alone too`() {
        val base = repo.commit("a", "a.txt", "1\n")
        repo.git("config", "core.splitIndex", "true")
        repo.git("update-index", "--split-index")
        assertTrue(hasSharedIndex())
        assertOnlyReads(base, repo)
        repo.write("a.txt", "2 longer\n")
        assertEquals(listOf("CHANGED a.txt"), load(base))
    }

    private fun hasSharedIndex() =
        Files.list(repo.path.resolve(".git")).use { files -> files.anyMatch { it.fileName.toString().startsWith("sharedindex.") } }

    fun `test an index that is yet to be split is not split by this`() {
        val base = repo.commit("a", "a.txt", "1\n")
        repo.git("config", "core.splitIndex", "true")
        assertOnlyReads(base, repo)
        assertFalse(hasSharedIndex())
    }

    fun `test a linked worktree uses its own index`() {
        val base = repo.commit("a", "a.txt", "1\n")
        val path = repo.path.resolveSibling("tree-${repo.path.fileName}")
        repo.git("worktree", "add", "--quiet", "-b", "side", path.toString())
        val tree = TestRepository(path)
        assertOnlyReads(base, tree)
        tree.write("staged.txt", "1\n")
        tree.git("add", "staged.txt")
        assertEquals(listOf("ADDED staged.txt"), load(base, tree))
        assertEmpty(load(base))
    }

    fun `test the copy of the index is kept until the index changes, and then goes away`() {
        repo.commit("a", "a.txt", "1\n")
        val index = repo.path.resolve(".git/index")
        val copies = GitIndexCopy()
        val copy = inBackground { copies.of(git()) }
        assertEquals(-1L, Files.mismatch(index, copy))

        // What Git learned about time stamps stays in the copy.
        Files.write(copy, byteArrayOf(1))
        assertEquals(copy, inBackground { copies.of(git()) })
        assertEquals(1L, Files.size(copy))

        // A Git process that was stopped leaves its lock behind.
        val lock = Files.createFile(copy.resolveSibling("${copy.fileName}.lock"))
        repo.commit("b", "b.txt", "1\n")
        assertEquals(copy, inBackground { copies.of(git()) })
        assertEquals(-1L, Files.mismatch(index, copy))
        assertFalse(Files.exists(lock))

        copies.close()
        assertFalse(Files.exists(copy.parent))
    }

    fun `test renames are found whatever the user's limit, but not at any price`() {
        fun text(i: Int) = (1..8).joinToString("\n") { "file $i line $it" }
        repo.git("config", "diff.renameLimit", "1")
        for (i in 1..3) repo.write("old/$i.txt", text(i))
        val few = repo.commit("few")
        // Git pairs files with the same name first, without looking at the limit.
        for (i in 1..3) repo.write("new/new$i.txt", text(i) + "\nmore")
        for (i in 1..3) repo.delete("old/$i.txt")
        repo.git("add", "--all")
        assertEquals((1..3).map { "CHANGED new/new$it.txt from old/$it.txt" }, load(few))

        for (i in 1..401) repo.write("many/$i.txt", text(i))
        val many = repo.commit("many")
        for (i in 1..401) repo.delete("many/$i.txt")
        for (i in 1..401) repo.write("moved/new$i.txt", text(i) + "\nmore")
        repo.git("add", "--all")
        assertEquals(setOf("ADDED", "DELETED"), load(many).mapTo(HashSet()) { it.substringBefore(' ') })
    }

    fun `test a partial clone is never completed from the server`() {
        repo.git("config", "uploadpack.allowFilter", "true")
        val text = (1..8).joinToString("\n") { "line $it" }
        val base = repo.commit("a", "old.txt", text)
        repo.git("mv", "old.txt", "new.txt")
        repo.commit("b", "new.txt", "$text\nmore")
        val path = repo.path.resolveSibling("partial-${repo.path.fileName}")
        TestRepository.git(repo.path, "clone", "--quiet", "--filter=blob:none", "file://${repo.path}", path.toString())
        val clone = TestRepository(path)
        fun missing() = clone.git("rev-list", "--objects", "--all", "--missing=print").lines().filter { it.startsWith("?") }
        val before = missing()
        assertSize(1, before)

        // Telling that it was renamed takes the old text, which isn't here.
        assertEquals(listOf("ADDED new.txt", "DELETED old.txt"), load(base, clone))
        assertNull(inBackground { git(clone).content(base, "old.txt") })
        assertEquals(before, missing())
    }

    fun `test a repository with SHA-256 hashes and no commits`() {
        val path = Files.createDirectories(repo.path.resolveSibling("sha256-${repo.path.fileName}"))
        TestRepository.git(path, "init", "--quiet", "--object-format=sha256")
        val other = TestRepository(path)
        other.write("a.txt", "1\n")
        other.git("add", "--all")
        val resolution = inBackground { BaseResolver(git(other), path.resolve(".git")).resolve(Base.Uncommitted, "main") }
        assertEquals(listOf("ADDED a.txt"), load((resolution as Resolution.Found).commit, other))
    }
}
