package dev.toolbelt.mismatch

import com.intellij.codeInsight.daemon.impl.analysis.FileHighlightingSetting
import com.intellij.codeInsight.daemon.impl.analysis.HighlightLevelUtil
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.EditorCustomElementRenderer
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.InlayProperties
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.psi.PsiDocumentManager
import com.intellij.util.DocumentUtil
import com.intellij.openapi.components.service
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import dev.toolbelt.core.ToolbeltSettings
import java.awt.Graphics
import java.awt.Rectangle

/** What happens to hints while the code, the settings or the editor change. */
class EditingTest : MismatchTestCase() {
    fun `test typing keeps the old hint until new results are in`() {
        open("fun take(x: Int) {}\nfun t() {\n    take(\"a\")\n}\n")
        val inlay = inlays().single()

        edit { insertString(text.indexOf("\")"), "bc") }
        assertSame("the hint went before the new results came", inlay, inlays().single())
        highlight()
        assertSame("the hint was replaced though it says the same", inlay, inlays().single())

        edit { replaceString(text.indexOf("\"abc\""), text.indexOf("\"abc\"") + 5, "1.5") }
        assertEquals(listOf("needs Int, got String"), hints())
        highlight()
        assertSame(inlay, inlays().single())
        assertEquals(listOf("needs Int, got Double"), hints())
    }

    fun `test a fixed error loses its hint with the next results`() {
        open("val a: Int = \"a\"\nval b: Int = \"b\"\n")
        edit { replaceString(text.indexOf("\"a\""), text.indexOf("\"a\"") + 3, "1") }
        highlight()
        assertEquals("val a: Int = 1\nval b: Int = \"b\" ⟹ needs Int, got String\n", annotated())
    }

    fun `test deleting the code removes its hint at once`() {
        open("val a: Int = 1\nval b: Int = \"b\"\nval c: Int = null\n")
        edit { deleteString(text.indexOf("val b"), text.indexOf("val c")) }
        assertEquals("val a: Int = 1\nval c: Int = null ⟹ needs non-null Int\n", annotated())
    }

    fun `test deleting code in a bulk change`() {
        open("val a: Int = 1\nval b: Int = \"b\"\nval c: Int = null\n")
        edit { DocumentUtil.executeInBulk(this) { deleteString(text.indexOf("val b"), text.indexOf("val c")) } }
        assertEquals("val a: Int = 1\nval c: Int = null ⟹ needs non-null Int\n", annotated())
    }

    fun `test joining the line above does not bring the hint along`() {
        open("val a: Int = 1\nval b: Int = \"b\"")
        edit { deleteString(text.indexOf("\nval b"), textLength) }
        assertEquals("val a: Int = 1", annotated())
    }

    fun `test the hint stays on its line when lines are added around it`() {
        open("val a: Int = \"a\"\n")
        edit { insertString(0, "\n\n") }
        edit { insertString(text.indexOf("\"a\"") + 3, "\n") }
        edit { insertString(text.indexOf("\"a\"") + 3, " // why") }
        assertEquals("\n\nval a: Int = \"a\" // why ⟹ needs Int, got String\n\n", annotated())
        highlight()
        assertEquals("\n\nval a: Int = \"a\" // why ⟹ needs Int, got String\n\n", annotated())
    }

    fun `test a second mismatch joins the hint on its line`() {
        open("fun f(a: Int, b: Int) {}\nfun t() { f(\"a\", 1) }")
        edit { replaceString(text.indexOf("1)"), text.indexOf("1)") + 1, "2.0") }
        highlight()
        assertEquals(listOf("\"a\": needs Int, got String · 2.0: needs Int, got Double"), hints())
    }

    fun `test switching the feature off and on`() {
        open("val a: Int = \"a\"")
        switch(false)
        assertEmpty(hints())
        highlight()
        assertEmpty(hints())
        switch(true)
        highlight()
        assertEquals(listOf("needs Int, got String"), hints())
    }

    fun `test unloading the plugin removes the hints`() {
        open("val a: Int = \"a\"")
        runInEdtAndWait { service<MismatchHintsOwner>().dispose() }
        assertEmpty(hints())
    }

    fun `test switching the file's highlighting off`() {
        open("val a: Int = \"a\"")
        level(FileHighlightingSetting.SKIP_HIGHLIGHTING)
        try {
            highlight()
            assertEmpty(hints())
        } finally {
            // The setting belongs to the file's path, which every test shares.
            level(FileHighlightingSetting.FORCE_HIGHLIGHTING)
        }
        highlight()
        assertEquals(listOf("needs Int, got String"), hints())
    }

    fun `test settings`() {
        open("class User; class UserEntity\nfun f(x: Result<UserEntity>) { val y: Result<User> = x }\nval s: String = null")
        assertEquals(listOf("Result<T: needs User got UserEntity>", "needs non-null String"), hints())

        settings { copy(nullability = false) }
        highlight()
        assertEquals(listOf("Result<T: needs User got UserEntity>"), hints())

        settings { copy(nameParameters = false) }
        highlight()
        assertEquals(listOf("Result<needs User got UserEntity>"), hints())

        settings { copy(maxLength = 30) }
        highlight()
        assertEquals(listOf("needs User, got UserEntity"), hints())
    }

    fun `test the tooltip has both types in full`() {
        open("fun f(x: Map<String, List<Int>>) { val y: Map<String, List<Long>> = x }")
        val tooltip = inlays().single().renderer.hint.tooltip
        assertTrue(tooltip, "Map&lt;String, List&lt;Long&gt;&gt;" in tooltip)
        assertTrue(tooltip, "Map&lt;String, List&lt;Int&gt;&gt;" in tooltip)
        assertTrue(tooltip, tooltip.indexOf("Needs") < tooltip.indexOf("List&lt;Long") && tooltip.indexOf("List&lt;Long") < tooltip.indexOf("Got"))
    }

    fun `test the hint comes after the IDE's hints and before Git blame`() {
        open("val a: Int = \"a\"")
        val (ide, own, blame) = runInEdtAndGet {
            val editor = myFixture.editor
            // Added last and first, so that the order can only come from the priority.
            // The lowest priority that works. The editor negates it, and -Int.MIN_VALUE is still the smallest Int.
            val blame = editor.addLineEnd(Int.MIN_VALUE + 1)
            val ide = editor.addLineEnd(0)
            Triple(ide.bounds!!, inlays().single().bounds!!, blame.bounds!!)
        }
        assertTrue("$ide $own $blame", ide.x + ide.width <= own.x && own.x + own.width <= blame.x)
    }

    fun `test two editors on one file`() {
        open("val a: Int = \"a\"")
        val other = runInEdtAndGet { EditorFactory.getInstance().createEditor(myFixture.editor.document, project, EditorKind.MAIN_EDITOR) }
        try {
            runInEdtAndWait { MismatchInlays.show(other, inlays().map { it.renderer.hint }) }
            edit { deleteString(0, textLength) }
            runInEdtAndWait { assertEmpty(MismatchInlays.inlays(other)) }
            assertEmpty(hints())
        } finally {
            runInEdtAndWait { EditorFactory.getInstance().releaseEditor(other) }
        }
    }

    private fun com.intellij.openapi.editor.Editor.addLineEnd(priority: Int): Inlay<*> = inlayModel.addAfterLineEndElement(
        document.textLength,
        InlayProperties().relatesToPrecedingText(true).priority(priority),
        object : EditorCustomElementRenderer {
            override fun calcWidthInPixels(inlay: Inlay<*>) = 20
            override fun paint(inlay: Inlay<*>, g: Graphics, region: Rectangle, attributes: TextAttributes) = Unit
        },
    )!!

    private fun inlays() = runInEdtAndGet { MismatchInlays.inlays(myFixture.editor) }

    private fun edit(change: Document.() -> Unit) = runInEdtAndWait {
        WriteCommandAction.runWriteCommandAction(project) { myFixture.editor.document.change() }
        PsiDocumentManager.getInstance(project).commitAllDocuments()
    }

    private fun level(setting: FileHighlightingSetting) =
        runInEdtAndWait { HighlightLevelUtil.forceRootHighlighting(myFixture.file, setting) }

    private fun switch(on: Boolean) = runInEdtAndWait { ToolbeltSettings.getInstance().setEnabled(MismatchFeature.id, on) }
}
