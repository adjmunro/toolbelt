package nz.adjmunro.toolbelt.blame

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.keymap.KeymapManager
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import java.awt.datatransfer.DataFlavor

class BlameActionsTest : GitBlameTestCase() {
    fun `test Copy Commit Ref copies the full hash of the caret line's commit`() {
        write("a.txt", "one\ntwo\n")
        val first = commit("First")
        write("a.txt", "one\nTWO\n")
        val second = commit("Second")
        openProject()
        val editor = open("a.txt")
        waitForBlame(editor, "Ada, just now · First")

        assertEquals(first, copyRef(editor))
        editor.moveTo(1)
        // At once, without waiting for the text to follow.
        assertEquals(second, copyRef(editor))
        assertEquals(40, second.length)
    }

    fun `test the commit actions are hidden when the line has no commit`() {
        write("a.txt", "one\n")
        commit("First")
        write("untracked.txt", "x\n")
        openProject()
        val editor = open("a.txt")
        waitForBlame(editor, "Ada, just now · First")
        assertTrue(presentation("nz.adjmunro.toolbelt.blame.CopyCommitRef", editor).isVisible)
        assertTrue(presentation("nz.adjmunro.toolbelt.blame.ShowCommitInLog", editor).isVisible)

        editor.type(0, "x")
        waitForBlame(editor, "Uncommitted")
        assertFalse(presentation("nz.adjmunro.toolbelt.blame.CopyCommitRef", editor).isEnabledAndVisible)
        assertFalse(presentation("nz.adjmunro.toolbelt.blame.ShowCommitInLog", editor).isEnabledAndVisible)

        val untracked = open("untracked.txt")
        letEverythingSettle()
        assertFalse(presentation("nz.adjmunro.toolbelt.blame.CopyCommitRef", untracked).isEnabledAndVisible)
    }

    fun `test right-click on the blame text offers the commit actions`() {
        write("a.txt", "one\n")
        commit("First")
        openProject()
        val editor = open("a.txt")
        waitForBlame(editor, "Ada, just now · First")

        val menu = runInEdtAndGet { editor.blameInlays().single().let { it.renderer.getContextMenuGroup(it) } }
        val ids = (menu as DefaultActionGroup).childActionsOrStubs.mapNotNull { ActionManager.getInstance().getId(it) }
        assertEquals(
            listOf("nz.adjmunro.toolbelt.blame.CopyCommitRef", "nz.adjmunro.toolbelt.blame.ShowCommitInLog", "nz.adjmunro.toolbelt.blame.ToggleInline"),
            ids,
        )

        editor.type(0, "x")
        waitForBlame(editor, "Uncommitted")
        assertNull("the editor's own menu", runInEdtAndGet { editor.blameInlays().single().let { it.renderer.getContextMenuGroup(it) } })
    }

    fun `test the toggle action flips inline blame`() {
        write("a.txt", "one\n")
        commit("First")
        openProject()
        val editor = open("a.txt")
        waitForBlame(editor, "Ada, just now · First")

        runInEdtAndWait { perform("nz.adjmunro.toolbelt.blame.ToggleInline", editor) }
        assertNull(editor.inlineBlame())
        runInEdtAndWait { perform("nz.adjmunro.toolbelt.blame.ToggleInline", editor) }
        waitForBlame(editor, "Ada, just now · First")
    }

    fun `test Copy Commit Ref sits at the top level of the editor menu and nothing has a shortcut`() {
        val actions = ActionManager.getInstance()
        val editorMenu = actions.getAction("EditorPopupMenu") as DefaultActionGroup
        assertTrue(editorMenu.childActionsOrStubs.any { actions.getId(it) == "nz.adjmunro.toolbelt.blame.CopyCommitRef" })
        for (id in actions.getActionIdList("nz.adjmunro.toolbelt.blame.")) {
            for (keymap in KeymapManager.getInstance().let { listOf(it.activeKeymap) }) assertEmpty(id, keymap.getShortcuts(id).toList())
        }
    }

    private fun copyRef(editor: com.intellij.openapi.editor.Editor): String? = runInEdtAndGet {
        CopyPasteManager.copyTextToClipboard("")
        perform("nz.adjmunro.toolbelt.blame.CopyCommitRef", editor)
        CopyPasteManager.getInstance().getContents(DataFlavor.stringFlavor)
    }
}
