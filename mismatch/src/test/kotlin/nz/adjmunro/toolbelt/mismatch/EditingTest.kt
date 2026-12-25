package nz.adjmunro.toolbelt.mismatch

import com.intellij.codeInsight.daemon.impl.analysis.FileHighlightingSetting
import com.intellij.codeInsight.daemon.impl.analysis.HighlightLevelUtil
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.EditorCustomElementRenderer
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.InlayProperties
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.psi.PsiDocumentManager
import com.intellij.util.DocumentUtil
import com.intellij.openapi.components.service
import com.intellij.testFramework.EditorTestUtil
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import nz.adjmunro.toolbelt.core.ToolbeltSettings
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

    fun `test undoing a deletion brings the hint back`() {
        open("val a: Int = 1\nval b: Int = \"b\"\nval c: Int = 2\n")
        val before = annotated()
        edit { deleteString(text.indexOf("val b"), text.indexOf("val c")) }
        assertEmpty(hints())
        runInEdtAndWait {
            myFixture.performEditorAction(IdeActions.ACTION_UNDO)
            PsiDocumentManager.getInstance(project).commitAllDocuments()
        }
        highlight()
        assertEquals(before, annotated())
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

    fun `test essential highlighting shows no hints, and none from before`() {
        open("fun g(): String = \"\"\nval a: Int = g()\nval b: Int = null\n")
        assertEquals(2, hints().size)
        level(FileHighlightingSetting.ESSENTIAL)
        try {
            // The first error goes, but not by touching the code its hint is about.
            edit { replaceString(text.indexOf("Int = g"), text.indexOf(" = g"), "String") }
            highlight()
            assertEmpty(hints())
        } finally {
            level(FileHighlightingSetting.FORCE_HIGHLIGHTING)
        }
        highlight()
        assertEquals(listOf("needs non-null Int"), hints())
    }

    fun `test only source editors get hints`() {
        open("val a: Int = \"a\"")
        val document = myFixture.editor.document
        val counts = listOf(EditorKind.MAIN_EDITOR, EditorKind.DIFF, EditorKind.CONSOLE, EditorKind.PREVIEW).associateWith { kind ->
            val editor = runInEdtAndGet { EditorFactory.getInstance().createEditor(document, project, kind) }
            try {
                runInEdtAndGet {
                    CodeInsightTestFixtureImpl.instantiateAndRun(myFixture.file, editor, intArrayOf(), false)
                    MismatchInlays.inlays(editor).size
                }
            } finally {
                runInEdtAndWait { EditorFactory.getInstance().releaseEditor(editor) }
            }
        }
        assertEquals(
            mapOf(EditorKind.MAIN_EDITOR to 1, EditorKind.DIFF to 0, EditorKind.CONSOLE to 0, EditorKind.PREVIEW to 0),
            counts,
        )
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

    fun `test hiding the hints about nullability alone`() {
        settings { copy(nullability = false) }
        check(
            """
            fun nested(x: Map<String, List<Int?>>) { val y: Map<String, List<Int>> = x }
            fun several(x: Pair<Int?, Int?>) { val y: Pair<Int, Int> = x }
            fun mixed(x: Pair<Int?, Int>) { val y: Pair<Int, Long> = x } ⟹ needs Pair<Int, Long>, got Pair<Int?, Int>
            fun plain(x: Int?) { val y: Int = x }
            """,
        )
    }

    fun `test the tooltip has both types in full`() {
        open("fun f(x: Map<String, List<Int>>) { val y: Map<String, List<Long>> = x }")
        val tooltip = tooltip()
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

    fun `test soft wraps leave the hint on its line`() {
        open("val a: Int = \"a\"\nval b = 1")
        val before = inlays().single()
        assertFalse(before.properties.isSoftWrappingDisabled)
        val (hint, blame, next) = runInEdtAndGet {
            val editor = myFixture.editor as EditorImpl
            // Room for the code, but not for the hint.
            EditorTestUtil.configureSoftWraps(editor, 24)
            MismatchInlays.show(editor, listOf(before.renderer.hint))
            val blame = editor.addLineEnd(Int.MIN_VALUE + 1, offset = editor.document.getLineEndOffset(0), wrap = false)
            Triple(inlays().single().bounds!!, blame.bounds!!, editor.offsetToXY(editor.document.getLineStartOffset(1)))
        }
        assertEquals("on the line of its code", 0, hint.y)
        assertEquals("no line of its own", hint.height, next.y)
        assertTrue("$hint $blame", hint.x + hint.width <= blame.x)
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

    private fun com.intellij.openapi.editor.Editor.addLineEnd(
        priority: Int,
        offset: Int = document.textLength,
        wrap: Boolean = true,
    ): Inlay<*> = inlayModel.addAfterLineEndElement(
        offset,
        InlayProperties().relatesToPrecedingText(true).priority(priority).disableSoftWrapping(!wrap),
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
