package dev.toolbelt.diffbase

/** The list of changed files, from real Git output. */
class ChangedFilesTest : GitTestCase() {
    private fun load(commit: String): List<String> = inBackground {
        GitIndexCopy().use { copies -> ChangedFiles.load(GitCli(project, file(repo.path)), commit, copies) }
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
}
