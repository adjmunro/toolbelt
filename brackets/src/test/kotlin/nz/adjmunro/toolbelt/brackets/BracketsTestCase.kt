package nz.adjmunro.toolbelt.brackets

import com.intellij.codeInsight.daemon.impl.indentGuide.IndentGuideRenderer
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.impl.DocumentMarkupModel
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import nz.adjmunro.toolbelt.core.ToolbeltSettings
import nz.adjmunro.toolbelt.core.testing.settleProjectSystem

/** Reads what the user sees in the open editor. Everything goes through the real daemon pass. */
abstract class BracketsTestCase : BasePlatformTestCase() {
    protected val settings: BracketsSettings get() = BracketsSettings.getInstance()

    override fun setUp() {
        super.setUp()
        settleProjectSystem(project)
    }

    override fun tearDown() {
        try {
            settings.update(BracketsSettings.Data())
            setFeature(true)
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    protected fun setFeature(on: Boolean) = ToolbeltSettings.getInstance().setEnabled(BracketsFeature.id, on)

    protected fun change(with: BracketsSettings.Data.() -> BracketsSettings.Data) = settings.update(settings.state.with())

    protected fun open(name: String, text: String) {
        myFixture.configureByText(name, text)
        myFixture.doHighlighting()
    }

    protected fun documentHighlighters(): List<RangeHighlighter> =
        DocumentMarkupModel.forDocument(myFixture.editor.document, project, true).allHighlighters.toList()

    protected fun brackets(): List<RangeHighlighter> =
        documentHighlighters().filter { it.textAttributesKey in BracketColors.KEYS }.sortedBy { it.startOffset }

    /** The text with every coloured bracket followed by its depth, such as `f(1a[2]2)1`. */
    protected fun coloured(): String {
        val result = StringBuilder(myFixture.editor.document.text)
        for (bracket in brackets().reversed()) {
            result.insert(bracket.endOffset, BracketColors.KEYS.indexOf(bracket.textAttributesKey) + 1)
        }
        return result.toString()
    }

    protected fun assertColours(name: String, text: String, expected: String) {
        open(name, text)
        assertEquals(expected, coloured())
    }

    protected fun guides(): List<RangeHighlighter> =
        documentHighlighters().filter { it.customRenderer is GuideRenderer }.sortedBy { it.startOffset }

    /** Zero-based first and last line of each guide's scope. */
    protected fun guideLines(): List<Pair<Int, Int>> {
        val document = myFixture.editor.document
        return guides().map { document.getLineNumber(it.startOffset) to document.getLineNumber(it.endOffset) }
    }

    protected fun activeGuideLines(): Pair<Int, Int>? {
        val document = myFixture.editor.document
        return EditorScope.of(myFixture.editor)?.activeGuide
            ?.let { document.getLineNumber(it.startOffset) to document.getLineNumber(it.endOffset) }
    }

    protected fun platformGuides(editor: Editor = myFixture.editor): List<RangeHighlighter> =
        editor.markupModel.allHighlighters.filter { it.customRenderer is IndentGuideRenderer }

    protected fun fades(): List<RangeHighlighter> = myFixture.editor.markupModel.allHighlighters
        .filter { it.layer == BracketsService.LAYER + 1 }
        .sortedBy { it.startOffset }

    /** Selects [text], deletes it and undoes that, which gives the document its old modification stamp back. */
    protected fun deleteAndUndo(text: String, between: () -> Unit = {}) {
        val before = myFixture.editor.document.text
        val at = before.indexOf(text)
        myFixture.editor.selectionModel.setSelection(at, at + text.length)
        myFixture.performEditorAction(IdeActions.ACTION_EDITOR_DELETE)
        assertEquals(before.length - text.length, myFixture.editor.document.textLength)
        between()
        myFixture.performEditorAction(IdeActions.ACTION_UNDO)
        assertEquals(before, myFixture.editor.document.text)
    }

    /** The brackets drawn faded, as text. */
    protected fun faded(): String = fades()
        .joinToString("") { it.document.charsSequence.substring(it.startOffset, it.endOffset) }
}
