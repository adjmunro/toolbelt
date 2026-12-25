package nz.adjmunro.toolbelt.bongocat

import com.intellij.openapi.application.WriteIntentReadAction
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.editor.ScrollType
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.util.ui.UIUtil
import java.awt.Point
import java.awt.Rectangle
import java.awt.event.InputMethodEvent
import java.awt.font.TextHitInfo
import java.awt.image.BufferedImage
import java.text.AttributedString
import java.util.EnumSet
import javax.swing.JComponent
import javax.swing.RepaintManager
import javax.swing.SwingUtilities
import nz.adjmunro.toolbelt.core.ToolbeltSettings

class BongoCatTest : BongoCatTestCase() {
    private fun caretPoint() = editor.visualPositionToXY(editor.caretModel.visualPosition)

    private fun moveCaretTo(line: Int, column: Int) {
        editor.caretModel.moveToOffset(editor.document.getLineStartOffset(line) + column)
        editor.scrollingModel.scrollToCaret(ScrollType.CENTER)
    }

    fun `test typing brings a cat that leaves nothing behind`() {
        open(lines)
        val before = editor.contentComponent.componentCount
        assertNull(cat())

        press("a")
        assertEquals(Frame.RIGHT, cat()!!.frame)
        press("b")
        val cat = cat()!!
        assertEquals(Frame.LEFT, cat.frame)
        assertTrue(cat.isTimerRunning)

        pass(500)
        assertEquals(Frame.MIDDLE, cat.frame)
        pass(500)

        assertNull(cat())
        assertFalse(cat.isTimerRunning)
        assertNull(cats.catIn(editor))
        assertEquals(before, editor.contentComponent.componentCount)
    }

    fun `test the cat goes by itself in real time`() {
        cats.now = { System.nanoTime() / 1_000_000 }
        open(lines)
        press("a")
        val cat = cat()!!

        PlatformTestUtil.waitWithEventsDispatching("the cat never left", { cat() == null }, 10)

        assertFalse(cat.isTimerRunning)
    }

    fun `test it sits centred ten pixels above the caret`() {
        open(lines)
        moveCaretTo(line = 100, column = 40)
        press("a")

        val caret = caretPoint()
        assertEquals(Rectangle(caret.x - 50, caret.y - 10 - 63, 100, 63), cat()!!.bounds)
    }

    fun `test with no room above it sits below the line`() {
        open(lines)
        editor.caretModel.moveToOffset(40)
        press("a")

        val caret = caretPoint()
        assertEquals(Point(caret.x - 50, caret.y + editor.lineHeight + 10), cat()!!.location)
    }

    fun `test it stays inside the view at both sides`() {
        open("\n".repeat(20) + "x".repeat(200), width = 400)
        editor.caretModel.moveToOffset(20)
        press("a")
        assertEquals(0, cat()!!.x)

        editor.caretModel.moveToOffset(editor.document.textLength)
        editor.scrollingModel.scrollToCaret(ScrollType.MAKE_VISIBLE)
        press("a")
        val view = editor.scrollingModel.visibleArea
        assertTrue(view.x > 0)
        assertTrue("${cat()!!.bounds} in $view", view.contains(cat()!!.bounds))
    }

    fun `test it keeps its place on screen when the text scrolls`() {
        open(lines)
        moveCaretTo(line = 100, column = 40)
        press("a")
        val view = editor.scrollingModel.visibleArea
        val onScreen = Point(cat()!!.x - view.x, cat()!!.y - view.y)

        editor.scrollingModel.scrollVertically(view.y + 57)

        val scrolled = editor.scrollingModel.visibleArea
        assertEquals(view.y + 57, scrolled.y)
        assertEquals(onScreen, Point(cat()!!.x - scrolled.x, cat()!!.y - scrolled.y))
    }

    fun `test the mouse and the focus go through it`() {
        open(lines)
        moveCaretTo(line = 100, column = 40)
        press("a")
        val cat = cat()!!

        val under = SwingUtilities.getDeepestComponentAt(editor.contentComponent, cat.x + 50, cat.y + 30)

        assertSame(editor.contentComponent, under)
        assertFalse(cat.isFocusable)
    }

    fun `test it repaints only its own patch`() {
        open(lines)
        moveCaretTo(line = 100, column = 40)
        press("a")
        val dirty = mutableListOf<Rectangle>()
        val original = RepaintManager.currentManager(editor.contentComponent)
        RepaintManager.setCurrentManager(object : RepaintManager() {
            override fun addDirtyRegion(c: JComponent, x: Int, y: Int, w: Int, h: Int) {
                if (c === editor.contentComponent || c is BongoCat) dirty += SwingUtilities.convertRectangle(c, Rectangle(x, y, w, h), editor.contentComponent)
            }
        })
        try {
            val patch = cat()!!.bounds
            pass(500)
            pass(500)

            assertNull(cat())
            assertFalse(dirty.isEmpty())
            dirty.forEach { assertTrue("$it in $patch", patch.contains(it)) }
        } finally {
            RepaintManager.setCurrentManager(original)
        }
    }

    fun `test BAM grows around the cat and then goes`() {
        open(lines)
        moveCaretTo(line = 100, column = 40)
        press("a".repeat(20))
        val before = cat()!!.bounds

        pass(500)

        val during = cat()!!.bounds
        assertEquals(Frame.BAM, cat()!!.frame)
        assertEquals(before.centerX, during.centerX, 1.0)
        assertEquals(before.centerY, during.centerY, 1.0)
        assertTrue("room for twice the size and the shake", during.width >= 210 && during.height >= 136)
        press("b", gap = 10)
        assertEquals("typing doesn't move it", during, cat()!!.bounds)
        pass(1500)
        assertEquals(Frame.RIGHT, cat()!!.frame)
        assertEquals("then it follows the caret again", caretPoint().x - 50, cat()!!.x)
    }

    fun `test BAM can be switched off`() {
        BongoCatSettings.getInstance().change { it.copy(bam = false) }
        open(lines)
        press("a".repeat(30))

        pass(500)

        assertEquals(Frame.MIDDLE, cat()!!.frame)
    }

    fun `test size applies to the next key`() {
        open(lines)
        moveCaretTo(line = 100, column = 40)
        press("a")
        BongoCatSettings.getInstance().change { it.copy(size = 200) }
        press("a")

        assertEquals(200, cat()!!.width)
        assertEquals(126, cat()!!.height)
    }

    fun `test switching off removes it at once and on again brings it back`() {
        open(lines)
        press("a")
        val cat = cat()!!

        ToolbeltSettings.getInstance().setEnabled(BongoCatFeature.id, false)
        assertNull(cat())
        assertFalse(cat.isTimerRunning)
        assertNull("the pictures are dropped too", cats.art)
        press("b")
        assertNull(cat())

        ToolbeltSettings.getInstance().setEnabled(BongoCatFeature.id, true)
        press("c")
        assertNotNull(cat())
        waitForArt()
    }

    fun `test only main editors get a cat`() {
        val document = EditorFactory.getInstance().createDocument(lines)
        for (kind in EnumSet.allOf(EditorKind::class.java)) {
            val other = EditorFactory.getInstance().createEditor(document, project, kind)
            try {
                press("a", other)
                assertEquals("$kind", kind == EditorKind.MAIN_EDITOR, cat(other) != null)
            } finally {
                EditorFactory.getInstance().releaseEditor(other)
            }
        }
    }

    fun `test a one-line field gets no cat`() {
        open("text")
        editor.isOneLineMode = true
        press("a")
        assertNull(cat())
    }

    fun `test closing the editor takes the cat with it`() {
        val other = EditorFactory.getInstance().createEditor(EditorFactory.getInstance().createDocument("a"), project, EditorKind.MAIN_EDITOR)
        val cat = try {
            press("a", other)
            cat(other)!!
        } finally {
            EditorFactory.getInstance().releaseEditor(other)
        }

        assertFalse(cat.isTimerRunning)
        assertNull(cats.catIn(other))
    }

    fun `test several carets get one cat at the primary one`() {
        open(lines)
        moveCaretTo(line = 100, column = 40)
        editor.caretModel.addCaret(editor.offsetToVisualPosition(editor.document.getLineStartOffset(101) + 10), true)
        press("ab")

        assertEquals(2, editor.caretModel.caretCount)
        assertTrue(editor.document.text.lines()[100].contains("ab") && editor.document.text.lines()[101].contains("ab"))
        val primary = editor.visualPositionToXY(editor.caretModel.primaryCaret.visualPosition)
        assertEquals(primary.x - 50, cat()!!.x)
        assertEquals(Frame.LEFT, cat()!!.frame)
    }

    fun `test text from an input method`() {
        open("")
        compose("にほ", committed = 0)
        assertNull("no key was typed yet", cat())

        compose("日本", committed = 2)

        assertEquals("日本", editor.document.text)
        assertEquals("one beat for each character", Frame.LEFT, cat()!!.frame)

        compose("한", committed = 0)
        assertNotNull("composing next to a cat", cat())
        compose("한", committed = 1)
        assertEquals("日本한", editor.document.text)
    }

    private fun compose(text: String, committed: Int) {
        val event = InputMethodEvent(
            editor.contentComponent,
            InputMethodEvent.INPUT_METHOD_TEXT_CHANGED,
            AttributedString(text).iterator,
            committed,
            TextHitInfo.leading(0),
            null,
        )
        WriteIntentReadAction.run { editor.contentComponent.dispatchEvent(event) }
    }

    fun `test a cat that can't be painted doesn't stop the editor painting`() {
        open(lines)
        press("a")
        waitForArt()
        cats.now = { error("no time") }
        val g = BufferedImage(800, 600, BufferedImage.TYPE_INT_RGB).createGraphics()

        val logged = LoggedErrorProcessor.executeAndReturnLoggedError {
            editor.contentComponent.paint(g)
            UIUtil.dispatchAllInvocationEvents()
        }

        assertEquals("no time", logged.message)
        assertNull(cat())
    }

    fun `test a broken cat doesn't get in the way of typing`() {
        open("")
        cats.now = { error("no time") }

        val logged = LoggedErrorProcessor.executeAndReturnLoggedError { press("abc") }

        assertEquals("no time", logged.message)
        assertEquals("abc", editor.document.text)
        assertNull(cat())

        cats.now = { time }
        ToolbeltSettings.getInstance().setEnabled(BongoCatFeature.id, false)
        ToolbeltSettings.getInstance().setEnabled(BongoCatFeature.id, true)
        press("d")
        assertNotNull("switching it off and on is the way back", cat())
    }

    fun `test something being cancelled is not a bug and doesn't end the show`() {
        open("")
        press("a")

        assertThrows(ProcessCanceledException::class.java) { cats.guarded { throw ProcessCanceledException() } }

        press("b")
        assertNotNull(cat())
    }

    fun `test closing one split in the middle of BAM leaves the other split's cat alone`() {
        open("")
        val split = EditorFactory.getInstance().createEditor(editor.document, project, EditorKind.MAIN_EDITOR) as EditorImpl
        press("a".repeat(20), split)
        press("a")
        time += 500
        val closing = cat(split)!!
        closing.catchUp()
        assertEquals(Frame.BAM, closing.frame)

        EditorFactory.getInstance().releaseEditor(split)

        assertFalse(closing.isTimerRunning)
        assertNull(cats.catIn(split))
        assertNotNull(cat())
    }
}
