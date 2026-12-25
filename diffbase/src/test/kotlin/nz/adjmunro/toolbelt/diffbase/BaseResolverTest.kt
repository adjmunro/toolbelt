package nz.adjmunro.toolbelt.diffbase

import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.Path

/** Which commit each kind of base stands for. */
class BaseResolverTest : GitTestCase() {
    private fun resolver(repo: TestRepository = this.repo): BaseResolver {
        val common = repo.path.resolve(repo.git("rev-parse", "--git-common-dir")).normalize()
        return BaseResolver(GitCli(project, file(repo.path)), common)
    }

    private fun resolve(base: Base, repo: TestRepository = this.repo): Resolution {
        val branch = repo.git("branch", "--show-current").ifEmpty { null }
        return inBackground { resolver(repo).resolve(base, branch) }
    }

    private fun commit(base: Base, repo: TestRepository = this.repo): String = when (val resolution = resolve(base, repo)) {
        is Resolution.Found -> resolution.commit
        is Resolution.Missing -> error(resolution.reason)
    }

    private fun parent(repo: TestRepository = this.repo): BaseResolver.Parent? {
        val branch = repo.git("branch", "--show-current").ifEmpty { null }
        return inBackground { resolver(repo).parent(branch) }
    }

    /** main, then one, then two on top of each other, with a commit each. Returns the tips. */
    private fun stack(): Triple<String, String, String> {
        val main = repo.commit("main 1", "main.txt", "1")
        repo.git("switch", "--quiet", "-c", "feat/one")
        val one = repo.commit("one", "one.txt", "1")
        repo.git("switch", "--quiet", "-c", "feat/two")
        val two = repo.commit("two", "two.txt", "1")
        return Triple(main, one, two)
    }

    fun `test uncommitted is HEAD`() {
        assertEquals(repo.head(), commit(Base.Uncommitted))
    }

    fun `test a repository without commits compares with nothing`() {
        val empty = TestRepository(repo.path.resolveSibling("empty-${repo.path.fileName}"))
        assertEquals(GitCli.EMPTY_TREE, commit(Base.Uncommitted, empty))
        assertTrue(resolve(Base.StackParent, empty) is Resolution.Missing)
        assertTrue(resolve(Base.local("main"), empty) is Resolution.Missing)
    }

    fun `test a commit by hash, and one that is not there`() {
        val first = repo.head()
        repo.commit("next", "a.txt", "1")
        assertEquals(first, commit(Base.Commit(first)))
        assertTrue(resolve(Base.Commit("0123456789012345678901234567890123456789")) is Resolution.Missing)
    }

    fun `test a branch is compared from the fork or from its tip`() {
        val (main, _, _) = stack()
        repo.git("switch", "--quiet", "main")
        val moved = repo.commit("main 2", "main.txt", "2")
        repo.git("switch", "--quiet", "feat/two")

        assertEquals(main, commit(Base.local("main")))
        assertEquals(moved, commit(Base.local("main", Base.Mode.DIRECT)))
    }

    fun `test a remote branch is not mistaken for a local one with the same name`() {
        val remote = repo.head()
        repo.git("update-ref", "refs/remotes/origin/x", remote)
        val local = repo.commit("next", "a.txt", "1")
        repo.git("branch", "origin/x")

        assertEquals(remote, commit(Base.remote("origin/x", Base.Mode.DIRECT)))
        assertEquals(local, commit(Base.local("origin/x", Base.Mode.DIRECT)))
    }

    fun `test a deleted branch and unrelated histories say so`() {
        assertEquals("Branch gone does not exist any more.", (resolve(Base.local("gone")) as Resolution.Missing).reason)
        repo.git("switch", "--quiet", "--orphan", "island")
        repo.commit("island")
        assertEquals("This branch has no history in common with main.", (resolve(Base.local("main")) as Resolution.Missing).reason)
    }

    fun `test the stack parent is the nearest local branch below`() {
        val (_, one, _) = stack()
        val parent = parent()!!
        assertEquals("feat/one", parent.name)
        assertEquals(one, parent.commit)
        assertEquals("it is the nearest local branch below this one", parent.reason)
    }

    fun `test a branch without commits yet has its parent at the same commit`() {
        val (_, _, two) = stack()
        repo.git("switch", "--quiet", "-c", "feat/three")
        assertEquals("feat/two", parent()!!.name)
        assertEquals(two, parent()!!.commit)
    }

    fun `test a new branch on top is not the parent of the one below`() {
        stack()
        repo.git("branch", "feat/three")
        assertEquals("feat/one", parent()!!.name)
    }

    fun `test old merged branches are not the parent`() {
        repo.git("branch", "old")
        val main = repo.commit("main 1", "main.txt", "1")
        repo.git("switch", "--quiet", "-c", "feature")
        repo.commit("work", "work.txt", "1")

        assertEquals("main", parent()!!.name)
        assertEquals(main, parent()!!.commit)
        assertEquals("it is the default branch", parent()!!.reason)
    }

    fun `test the default branch comes from the remote, and a stale local copy does not matter`() {
        repo.git("switch", "--quiet", "-c", "release")
        val fork = repo.commit("release 1", "release.txt", "1")
        repo.git("update-ref", "refs/remotes/origin/release", fork)
        repo.git("symbolic-ref", "refs/remotes/origin/HEAD", "refs/remotes/origin/release")
        repo.git("switch", "--quiet", "-c", "feature")
        repo.git("branch", "--force", "release", "main")
        repo.commit("work", "work.txt", "1")

        assertEquals("release", parent()!!.name)
        assertEquals(fork, parent()!!.commit)
    }

    fun `test the default branch itself is compared with its remote copy`() {
        val pushed = repo.head()
        repo.git("update-ref", "refs/remotes/origin/main", pushed)
        repo.commit("local", "a.txt", "1")
        assertEquals("origin/main", parent()!!.name)
        assertEquals(pushed, parent()!!.commit)
    }

    fun `test a detached HEAD still finds a branch below`() {
        val (_, one, _) = stack()
        repo.git("switch", "--quiet", "--detach")
        repo.commit("loose", "loose.txt", "1")
        assertEquals("feat/two", parent()!!.name)
        repo.git("switch", "--quiet", "--detach", one)
        assertNotNull(parent())
    }

    fun `test Graphite's database decides before anything else`() {
        val (main, _, _) = stack()
        graphite("feat/two" to ("main" to main), "main" to (null to null))
        val parent = parent()!!
        assertEquals("main", parent.name)
        assertEquals(main, parent.commit)
        assertEquals("Graphite has it as the parent", parent.reason)
    }

    fun `test the recorded commit is used once the parent was amended`() {
        val (_, one, _) = stack()
        graphite("feat/two" to ("feat/one" to one))
        repo.git("switch", "--quiet", "feat/one")
        repo.write("one.txt", "2")
        repo.git("commit", "--quiet", "--all", "--amend", "-m", "one, amended")
        repo.git("switch", "--quiet", "feat/two")

        // The merge-base is on main now, which would show the parent's changes as this branch's.
        assertEquals(one, parent()!!.commit)
    }

    fun `test a recorded commit from before a manual rebase is ignored`() {
        val (_, one, _) = stack()
        repo.git("switch", "--quiet", "feat/one")
        val moved = repo.commit("one again", "one.txt", "2")
        repo.git("rebase", "--quiet", "feat/one", "feat/two")
        graphite("feat/two" to ("feat/one" to one))
        assertEquals(moved, parent()!!.commit)
    }

    fun `test a recorded parent that was deleted leaves it to the next rule`() {
        val (_, one, _) = stack()
        graphite("feat/two" to ("gone" to one))
        assertEquals("feat/one", parent()!!.name)
        assertEquals("it is the nearest local branch below this one", parent()!!.reason)
    }

    fun `test older Graphite kept a JSON blob per branch`() {
        val (main, _, _) = stack()
        val json = repo.path.resolve(".git/metadata.json")
        Files.writeString(json, """{"parentBranchName":"main","parentBranchRevision":"$main"}""")
        repo.git("update-ref", "refs/branch-metadata/feat/two", repo.git("hash-object", "-w", json.toString()))
        assertEquals("main", parent()!!.name)
        assertEquals("Graphite has it as the parent", parent()!!.reason)
    }

    fun `test gh stack's file, with a merged branch skipped`() {
        val (main, one, _) = stack()
        val file = repo.path.resolve(".git/gh-stack")
        fun write(merged: Boolean) = Files.writeString(
            file,
            """{"schemaVersion":1,"repository":"o/r","stacks":[{"trunk":{"branch":"main","head":"$main"},"branches":[
                {"branch":"feat/one","head":"$one","base":"$main","pullRequest":{"number":1,"merged":$merged}},
                {"branch":"feat/two","base":"$one"}]}]}""",
        )
        write(merged = false)
        assertEquals("feat/one", parent()!!.name)
        assertEquals(one, parent()!!.commit)
        assertEquals("gh stack has it as the parent", parent()!!.reason)

        write(merged = true)
        assertEquals("main", parent()!!.name)
        assertEquals(main, parent()!!.commit)
    }

    fun `test damaged records leave it to the next rule`() {
        stack()
        Files.writeString(repo.path.resolve(".git/.graphite_metadata.db"), "SQLite format 3\u0000 but not really")
        Files.writeString(repo.path.resolve(".git/gh-stack"), "[{")
        assertEquals("feat/one", parent()!!.name)
    }

    fun `test a Graphite database with changes in a write-ahead log is not trusted`() {
        val (main, _, _) = stack()
        graphite("feat/two" to ("main" to main))
        val log = repo.path.resolve(".git/.graphite_metadata.db-wal")
        Files.createFile(log)
        assertEquals("main", parent()!!.name)
        Files.writeString(log, "newer")
        assertEquals("feat/one", parent()!!.name)
    }

    fun `test an enormous Graphite database is not read`() {
        val (main, _, _) = stack()
        graphite("feat/two" to ("main" to main))
        assertEquals("main", parent()!!.name)
        RandomAccessFile(repo.path.resolve(".git/.graphite_metadata.db").toFile(), "rw").use { it.setLength(40L * 1024 * 1024) }
        assertEquals("feat/one", parent()!!.name)
    }

    fun `test the user's signature setting neither runs GPG nor changes the parent`() {
        stack()
        val folder = Files.createTempDirectory("gpg")
        val log = folder.resolve("log")
        val gpg = Files.writeString(
            folder.resolve("gpg"),
            """
            #!/bin/sh
            case "$*" in
              *--verify*) echo verified >> '$log'; echo "gpg: a line that is not a commit" >&2 ;;
              *) cat > /dev/null; echo "[GNUPG:] SIG_CREATED D" >&2; printf -- '-----BEGIN PGP SIGNATURE-----\n\nx\n-----END PGP SIGNATURE-----\n' ;;
            esac
            """.trimIndent(),
        )
        gpg.toFile().setExecutable(true)
        repo.git("config", "gpg.program", gpg.toString())
        repo.git("config", "log.showSignature", "true")
        repo.git("commit", "--quiet", "--allow-empty", "--gpg-sign=key", "-m", "signed")
        repo.git("switch", "--quiet", "-c", "feat/three")
        // The setting is in force: a plain log does run it.
        repo.git("log", "-1")
        assertTrue(Files.exists(log))
        Files.delete(log)

        assertEquals("feat/two", parent()!!.name)
        assertFalse(Files.exists(log))
    }

    fun `test a worktree reads the records of the main repository`() {
        val (main, _, two) = stack()
        graphite("feat/two" to ("main" to main))
        repo.git("switch", "--quiet", "main")
        val worktree = repo.path.resolveSibling("worktree-${repo.path.fileName}")
        repo.git("worktree", "add", "--quiet", worktree.toString(), "feat/two")
        val other = TestRepository(worktree)
        assertEquals(two, commit(Base.Uncommitted, other))
        assertEquals("Graphite has it as the parent", parent(other)!!.reason)
        assertEquals(main, commit(Base.StackParent, other))
    }

    /** Builds a database with the columns Graphite 1.8 uses. */
    private fun graphite(vararg parents: Pair<String, Pair<String?, String?>>) =
        writeGraphite(repo.path.resolve(".git/.graphite_metadata.db"), parents.toMap())

    companion object {
        fun writeGraphite(database: Path, parents: Map<String, Pair<String?, String?>>) {
            fun quote(text: String?) = text?.let { "'$it'" } ?: "NULL"
            val sql = buildString {
                appendLine("CREATE TABLE IF NOT EXISTS branch_metadata (branch_name TEXT PRIMARY KEY NOT NULL, parent_branch_name TEXT,")
                appendLine("parent_branch_revision TEXT, last_submitted_version TEXT, state TEXT, children TEXT, branch_revision TEXT,")
                appendLine("validation_result TEXT, parent_head_revision TEXT);")
                for ((branch, parent) in parents) {
                    appendLine("INSERT INTO branch_metadata (branch_name, parent_branch_name, parent_branch_revision, validation_result)")
                    appendLine("VALUES (${quote(branch)}, ${quote(parent.first)}, ${quote(parent.second)}, 'VALID');")
                }
            }
            sqlite(database, sql)
        }

        fun sqlite(database: Path, sql: String) {
            val process = ProcessBuilder("/usr/bin/sqlite3", database.toString()).redirectErrorStream(true).start()
            process.outputStream.bufferedWriter().use { it.write(sql) }
            val output = process.inputStream.bufferedReader().readText()
            check(process.waitFor() == 0) { output }
        }
    }
}
