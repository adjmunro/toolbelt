package nz.adjmunro.toolbelt.catalogs

import com.intellij.codeInsight.hint.HintManager
import com.intellij.codeInsight.hint.HintManagerImpl
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.replaceService
import nz.adjmunro.toolbelt.core.ToolbeltSettings

private const val SORT = "nz.adjmunro.toolbelt.catalogs.sort"

class SortEntriesTest : CatalogTestCase() {
    private val hints = mutableListOf<String>()

    override fun setUp() {
        super.setUp()
        val recorder = object : HintManagerImpl() {
            override fun showErrorHint(editor: Editor, text: String) { hints += text }
            override fun showInformationHint(editor: Editor, text: String, position: Short) { hints += text }
        }
        ApplicationManager.getApplication().replaceService(HintManager::class.java, recorder, testRootDisposable)
    }

    private val text: String get() = myFixture.editor.document.text

    /** Opens a catalogue with exactly these characters in the file. */
    private fun open(text: String): VirtualFile {
        val path = "gradle/libs.versions.toml"
        val file = WriteAction.compute<VirtualFile, Throwable> {
            myFixture.findFileInTempDir(path)?.delete(this)
            myFixture.tempDirFixture.createFile(path).apply { setBinaryContent(text.toByteArray()) }
        }
        myFixture.openFileInEditor(file)
        return file
    }

    private fun sort() {
        // What the menu does, and then wait for it.
        assertTrue("not offered", isOffered())
        val job = CatalogSorting.getInstance(project).sort(myFixture.editor)
        PlatformTestUtil.waitWithEventsDispatching("Sorting never ended", { job.isCompleted }, 30)
    }

    private fun isOffered() = isOffered(SORT)

    /** Sorts [before], and once more to see that nothing changes then. */
    private fun assertSorts(before: String, after: String) {
        open(before.trimIndent())
        sort()
        assertEquals(after.trimIndent(), text)
        val stamp = myFixture.editor.document.modificationStamp
        sort()
        assertEquals("sorting again", after.trimIndent(), text)
        assertEquals("sorting again", stamp, myFixture.editor.document.modificationStamp)
    }

    fun `test the menu sorts the entries of every table and leaves the tables where they are`() {
        open("[libraries]\nzinc = \"a:z:1\"\nargon = \"a:a:1\"\n\n[versions]\nb = \"2\"\na = \"1\"\n")
        myFixture.testAction(ActionManager.getInstance().getAction(SORT))
        val expected = "[libraries]\nargon = \"a:a:1\"\nzinc = \"a:z:1\"\n\n[versions]\na = \"1\"\nb = \"2\"\n"
        PlatformTestUtil.waitWithEventsDispatching("Never sorted", { text == expected }, 30)
    }

    fun `test names are compared as Gradle sees them`() = assertSorts(
        """
        [versions]
        kotlinx-io = "7"
        Kotlin = "6"
        foo_bar = "2"
        foobar = "4"
        foo-baz = "3"
        kotlin-lang = "6.1"
        foo = "1"
        foo2 = "3.5"
        "quoted" = "8"
        """,
        """
        [versions]
        foo = "1"
        foo_bar = "2"
        foo-baz = "3"
        foo2 = "3.5"
        foobar = "4"
        Kotlin = "6"
        kotlin-lang = "6.1"
        kotlinx-io = "7"
        "quoted" = "8"
        """,
    )

    fun `test a blank line ends a section`() = assertSorts(
        """
        [versions]
        d = "1"
        c = "1"

        b = "1"
        a = "1"
          
        # Tools

        z = "1"
        y = "1"
        """,
        """
        [versions]
        c = "1"
        d = "1"

        a = "1"
        b = "1"
          
        # Tools

        y = "1"
        z = "1"
        """,
    )

    fun `test a comment at the top is the heading of its section`() = assertSorts(
        """
        [versions]
        # Everything for the build
        # and nothing else
        c = "1" # not newer, see the wiki
        a = "1"
        b = "1"
        """,
        """
        [versions]
        # Everything for the build
        # and nothing else
        a = "1"
        b = "1"
        c = "1" # not newer, see the wiki
        """,
    )

    fun `test comments move with their entries once there are several`() = assertSorts(
        """
        [versions]
        # About c
        c = "1"
        d = "1"
        # About a,
        # on two lines
        a = "1"
        # b = "off"

        # Heading
        z = "1"
        y = "1"
        """,
        """
        [versions]
        # About a,
        # on two lines
        a = "1"
        # About c
        c = "1"
        d = "1"
        # b = "off"

        # Heading
        y = "1"
        z = "1"
        """,
    )

    fun `test everything on the lines of an entry stays as it is`() = assertSorts(
        """
        [libraries]   # all of them
          zinc    =    { module = "a:z",   version = { strictly = "1" }  }   # why
        	argon={module="a:a"}  
        [bundles]
        two = [
            # The one that needs it
            "zinc",

            "argon", # last
        ] # two
        both = ["zinc",
          "argon"]
        many = QUOTES
        a = "1"

        QUOTES
        """.replace("QUOTES", "\"\"\""),
        """
        [libraries]   # all of them
        	argon={module="a:a"}  
          zinc    =    { module = "a:z",   version = { strictly = "1" }  }   # why
        [bundles]
        both = ["zinc",
          "argon"]
        many = QUOTES
        a = "1"

        QUOTES
        two = [
            # The one that needs it
            "zinc",

            "argon", # last
        ] # two
        """.replace("QUOTES", "\"\"\""),
    )

    fun `test the keys of one library stay together and in order`() = assertSorts(
        """
        [libraries]
        zinc.version.ref = "z"
        zinc.module = "a:zinc"
        argon.module = "a:argon"
        argon.version = "1"

        [libraries.boron]
        version = "1"
        module = "a:boron"
        [plugins]
        b = "b:1"
        a = "a:1"
        """,
        """
        [libraries]
        argon.module = "a:argon"
        argon.version = "1"
        zinc.version.ref = "z"
        zinc.module = "a:zinc"

        [libraries.boron]
        version = "1"
        module = "a:boron"
        [plugins]
        a = "a:1"
        b = "b:1"
        """,
    )

    fun `test only the tables that the selection touches`() {
        val before = "[versions]\nb = \"1\"\na = \"1\"\n[libraries]\nd = \"g:d\"\nc = \"g:c\"\n[plugins]\nf = \"f:1\"\ne = \"e:1\"\n"
        open(before)
        val from = before.indexOf("d = ")
        // The whole lines of the table, up to where the next one starts.
        myFixture.editor.selectionModel.setSelection(from, before.indexOf("[plugins]"))
        sort()
        assertEquals("[versions]\nb = \"1\"\na = \"1\"\n[libraries]\nc = \"g:c\"\nd = \"g:d\"\n[plugins]\nf = \"f:1\"\ne = \"e:1\"\n", text)
        assertEquals("c = \"g:c\"\nd = \"g:d\"\n", myFixture.editor.selectionModel.selectedText)
        myFixture.editor.selectionModel.setSelection(text.indexOf("a = "), text.indexOf("libraries"))
        sort()
        assertEquals("[versions]\na = \"1\"\nb = \"1\"\n[libraries]\nc = \"g:c\"\nd = \"g:d\"\n[plugins]\nf = \"f:1\"\ne = \"e:1\"\n", text)
    }

    fun `test the caret stays with its entry`() {
        open("[versions]\n# Heading\nbb = \"1\"\nccc = \"1\"\na = \"1\"")
        fun caretAt(offset: Int) = myFixture.editor.caretModel.moveToOffset(offset)
        caretAt(text.indexOf("cc ="))
        sort()
        assertEquals(text.indexOf("cc ="), myFixture.editor.caretModel.offset)
        open("[versions]\nb = \"1\"\na = \"1\"")
        caretAt(text.length)
        sort()
        assertEquals(text.indexOf("\nb ="), myFixture.editor.caretModel.offset)
    }

    fun `test the file keeps its line endings, and a last line without one`() {
        val file = open("[versions]\r\nb = \"1\" # é\r\na = \"1\"\r\n\r\n[libraries]\r\nd = \"g:d\"\r\nc = \"g:c\"")
        sort()
        FileDocumentManager.getInstance().saveAllDocuments()
        assertEquals("[versions]\r\na = \"1\"\r\nb = \"1\" # é\r\n\r\n[libraries]\r\nc = \"g:c\"\r\nd = \"g:d\"", String(file.contentsToByteArray()))
    }

    fun `test sorts what is on screen, and one undo takes only that back`() {
        val file = open("[versions]\nb = \"1\"\na = \"1\"\n[plugins]\nd = \"d:1\"\nc = \"c:1\"\n")
        val end = text.indexOf("[plugins]")
        WriteCommandAction.runWriteCommandAction(project) { myFixture.editor.document.insertString(end, "Unsaved = \"1\"\n0 = \"1\"\n") }
        val typed = text
        sort()
        assertEquals("[versions]\n0 = \"1\"\na = \"1\"\nb = \"1\"\nUnsaved = \"1\"\n[plugins]\nc = \"c:1\"\nd = \"d:1\"\n", text)
        assertEquals("nothing is saved", "[versions]\nb = \"1\"\na = \"1\"\n[plugins]\nd = \"d:1\"\nc = \"c:1\"\n", String(file.contentsToByteArray()))
        myFixture.performEditorAction(IdeActions.ACTION_UNDO)
        assertEquals(typed, text)
    }

    fun `test a file with a syntax error is left alone, and says why`() {
        for (broken in listOf(
            "[versions]\nb = \"1\"\na = \n",
            "[versions]\nb = \"1\"\na = \"1\n",
            "[versions]\nb = \"1\" a = \"1\"\n",
            "[versions] b = \"1\"\na = \"1\"\n",
            "[versions]\nb = \"1\"\na = \"1\"\n[libraries\n",
            "[versions]\nb = \"1\"\na = \"1\"\noops\n",
        )) {
            open(broken)
            sort()
            assertEquals(broken, text)
            assertTrue(broken, hints.removeLast().contains("syntax error"))
        }
    }

    fun `test says so when there is nothing to do`() {
        open("[versions]\na = \"1\"\nb = \"1\"\n")
        sort()
        assertTrue(hints.single().contains("already sorted"))
    }

    fun `test offered in catalogues only, and not when off`() {
        myFixture.configureFromExistingVirtualFile(myFixture.addFileToProject("other.toml", "[b]\nb = 1\na = 1").virtualFile)
        assertFalse(isOffered())
        open("[versions]\nb = \"1\"\na = \"1\"")
        assertTrue(isOffered())
        settings.change { it.copy(sorting = false) }
        assertFalse(isOffered())
        settings.change { it.copy(sorting = true) }
        assertTrue(isOffered())
        ToolbeltSettings.getInstance().setEnabled("catalogs", false)
        assertFalse(isOffered())
    }
}
