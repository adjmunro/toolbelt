package nz.adjmunro.toolbelt.diffbase

import com.intellij.ide.util.treeView.AbstractTreeNode
import com.intellij.ide.util.treeView.AbstractTreeStructureBase
import com.intellij.openapi.editor.colors.ColorKey
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.vcs.FileStatus
import com.intellij.openapi.vcs.changes.ChangeListManager
import com.intellij.openapi.vcs.changes.VcsDirtyScopeManager
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.util.ui.UIUtil
import java.nio.file.Files
import kotlinx.coroutines.job

/** Colours and deleted files in the real Project and Android views. */
class ProjectTreeTest : GitTestCase() {

    private fun mark(node: AbstractTreeNode<*>): String {
        fun color(key: ColorKey) = DiffColors.treeColor(key)
        return when (node.presentation.forcedTextForeground) {
            color(DiffColors.NEW_FILE) -> " new"
            color(DiffColors.CHANGED_FILE) -> " changed"
            color(DiffColors.DELETED_FILE) -> " deleted"
            color(DiffColors.CHANGED_FOLDER) -> " *"
            UIUtil.getTreeForeground() -> " plain"
            else -> "" // The IDE's own colour for the file.
        }
    }

    /** Only nodes with a colour, indented, folders marked with a star. */
    private fun show(structure: AbstractTreeStructureBase): String = structure.nodes().drop(1).map { (depth, node) ->
        val name = node.presentation.presentableText ?: node.presentation.coloredText.joinToString("") { it.text }
        val location = node.presentation.locationString?.takeIf { '/' !in it }?.let { " ($it)" }.orEmpty()
        Triple(depth, name + location, mark(node))
    }.filter { it.third.isNotEmpty() }.joinToString("\n") { (depth, name, mark) -> "  ".repeat(depth - 1) + name + mark }

    private fun files() = show(FilesPane(project).structure())
    private fun android() = show(AndroidPane(project).structure())

    private fun androidProject() {
        repo.write("app/src/main/AndroidManifest.xml", "<manifest package=\"com.example\"/>")
        repo.write("app/src/main/java/com/example/Main.kt", "class Main")
        repo.write("app/src/main/java/com/example/Same.kt", "class Same")
        repo.write("app/src/main/java/com/example/Gone.kt", "class Gone")
        repo.write("app/src/main/java/com/example/sub/deep/Deep.kt", "class Deep")
        repo.write("app/src/main/res/values/strings.xml", "<resources/>")
        repo.write("app/src/main/res/values-de/strings.xml", "<resources/>")
        repo.write("app/src/main/res/values-fr/strings.xml", "<resources/>")
        repo.write("app/src/main/res/layout/a.xml", "<x/>")
        repo.write("app/src/main/res/layout/gone.xml", "<x/>")
        repo.write("app/src/main/res/raw/gone.txt", "1")
        repo.commit("a")
        repo.write("app/src/main/java/com/example/Main.kt", "class Main { val x = 1 }")
        repo.write("app/src/main/java/com/example/New.kt", "class New")
        repo.write("app/src/main/res/values-de/strings.xml", "<resources></resources>")
        repo.delete("app/src/main/java/com/example/Gone.kt")
        repo.delete("app/src/main/java/com/example/sub/deep/Deep.kt")
        Files.delete(repo.path.resolve("app/src/main/java/com/example/sub/deep"))
        Files.delete(repo.path.resolve("app/src/main/java/com/example/sub"))
        repo.delete("app/src/main/res/layout/gone.xml")
        repo.delete("app/src/main/res/values-fr/strings.xml")
        repo.delete("app/src/main/res/raw/gone.txt")
        Files.delete(repo.path.resolve("app/src/main/res/raw"))
        register()
        AndroidProject.setUp(module, file("app"), testRootDisposable)
    }

    fun `test the Android view`() {
        androidProject()
        assertEquals("", android())
        pick(Base.Uncommitted)
        assertEquals(
            """
            ${module.name} *
              java *
                com *
                  example *
                    sub.deep deleted
                      Deep.kt deleted
                    Gone.kt deleted
                    Main changed
                    New new
              res *
                raw deleted
                  gone.txt deleted
                layout *
                  gone.xml deleted
                values *
                  strings *
                    strings.xml changed
                  strings.xml (values-fr) deleted
            """.trimIndent(),
            android(),
        )
    }

    fun `test the Project view`() {
        androidProject()
        assertEquals("", files())
        pick(Base.Uncommitted)
        assertEquals(
            """
            app *
              src *
                main *
                  java *
                    com *
                      example *
                        sub.deep deleted
                          Deep.kt deleted
                        Gone.kt deleted
                        Main changed
                        New new
                  res *
                    layout *
                      gone.xml deleted
                    raw deleted
                      gone.txt deleted
                    values-de *
                      strings.xml changed
                    values-fr *
                      strings.xml deleted
            """.trimIndent(),
            files(),
        )
    }

    fun `test the settings for colours and deleted files work alone`() {
        androidProject()
        pick(Base.Uncommitted)
        DiffBaseSettings.getInstance().update(DiffBaseSettings.Data(ghostFiles = false))
        assertFalse(android(), " deleted\n" in android() + "\n" && "gone.xml" in android())
        assertTrue("Main changed" in android())
        DiffBaseSettings.getInstance().update(DiffBaseSettings.Data(treeColours = false))
        assertEquals(listOf("deleted"), android().lines().map { it.substringAfterLast(' ') }.distinct())
    }

    fun `test off leaves no colours and no deleted files`() {
        androidProject()
        pick(Base.Uncommitted)
        pick(null)
        assertEquals("", files())
        assertEquals("", android())
    }

    fun `test a file that equals the base is plain, whatever the IDE thinks of it`() {
        repo.commit("a", "app/a.txt", "1\n")
        val first = repo.head()
        repo.commit("b", "app/a.txt", "2\n")
        repo.write("app/a.txt", "1\n")
        register()
        PsiTestUtil.addContentRoot(module, file("app"))
        ChangeListManager.getInstance(project).let { manager ->
            VcsDirtyScopeManager.getInstance(project).markEverythingDirty()
            waitUntil("the IDE knows the file changed") {
                manager.getStatus(file("app/a.txt")) == FileStatus.MODIFIED
            }
        }
        pick(Base.Commit(first))
        assertEmpty(changes())
        assertTrue(files(), "a.txt plain" in files())
    }

    fun `test a deleted file opens as the base had it, read-only, in one tab`() {
        androidProject()
        pick(Base.Uncommitted)
        val ghost = AndroidPane(project).structure().nodes().map { it.second }.filterIsInstance<GhostFileNode>().single { it.value.path.endsWith("Gone.kt") }
        fun opened() = FileEditorManager.getInstance(project).openFiles.filterIsInstance<BaseVersionFile>()

        ghost.navigate(true)
        waitUntil("the file is open") { opened().isNotEmpty() }
        val file = opened().single()
        assertEquals("class Gone", FileDocumentManager.getInstance().getDocument(file)!!.text)
        assertFalse(file.isWritable)

        fun running() = service.scope.coroutineContext.job.children.toSet()
        val others = running()
        ghost.navigate(true)
        waitUntil("it was opened again") { (running() - others).isEmpty() }
        assertEquals(1, opened().size)
    }

    fun `test the folder of a submodule at another commit is coloured`() {
        val library = TestRepository(repo.path.resolveSibling("library-${repo.path.fileName}"))
        library.commit("a", "a.txt", "1\n")
        for (name in listOf("moved", "same")) {
            repo.git("-c", "protocol.file.allow=always", "submodule", "--quiet", "add", library.path.toString(), "libs/$name")
        }
        repo.commit("submodules")
        val inner = TestRepository(repo.path.resolve("libs/moved"))
        inner.commit("b", "b.txt", "1\n")
        val (outer, _) = register(repo, inner)
        PsiTestUtil.addContentRoot(module, file("libs"))
        pick(Base.Uncommitted, outer)
        assertEquals("libs *\n  moved *", files())
    }
}
