package nz.adjmunro.toolbelt.brackets

import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.MarkupModel
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.testFramework.fixtures.BasePlatformTestCase

/** A keystroke can interrupt a pass at any point. Nothing may be lost, doubled or left behind. */
class HighlighterLayerTest : BasePlatformTestCase() {
    private lateinit var painter: Painter

    private class Painter(val markup: MarkupModel) : HighlighterLayer.Painter {
        override fun create(start: Int, end: Int, style: Int): RangeHighlighter =
            markup.addRangeHighlighter(BracketColors.KEYS[style], start, end, 1, HighlighterTargetArea.EXACT_RANGE)

        override fun restyle(highlighter: RangeHighlighter, style: Int) =
            highlighter.also { it.setTextAttributesKey(BracketColors.KEYS[style]) }

        override fun remove(highlighter: RangeHighlighter) = markup.removeHighlighter(highlighter)
    }

    override fun setUp() {
        super.setUp()
        myFixture.configureByText("a.txt", "(".repeat(2000))
        painter = Painter(myFixture.editor.markupModel)
    }

    private fun ranges(offsets: IntProgression, style: (Int) -> Int): Ranges =
        Ranges.Builder().apply { for (offset in offsets) add(offset, offset + 1, style(offset)) }.build()

    private fun onScreen(): List<Pair<Int, Int>> = painter.markup.allHighlighters
        .filter { it.layer == 1 }
        .map { it.startOffset to BracketColors.KEYS.indexOf(it.textAttributesKey) }
        .sortedWith(compareBy({ it.first }, { it.second }))

    fun `test an interrupted change carries on from wherever it stopped`() {
        val old = ranges(0 until 2000 step 2) { 0 }
        // Keeps some, restyles some, removes some and adds some.
        val new = ranges(0 until 2000 step 3) { if (it % 4 == 0) 1 else 0 }
        val expected = (0 until 2000 step 3).map { it to if (it % 4 == 0) 1 else 0 }
        for (stopAt in 1..9) {
            var layer = HighlighterLayer.EMPTY.changeTo(old, painter).layer
            var checks = 0
            val interrupted = layer.changeTo(new, painter) { if (++checks == stopAt) throw ProcessCanceledException() }
            assertNotNull("stopped at check $stopAt", interrupted.cancelled)

            layer = interrupted.layer.changeTo(new, painter).layer
            assertEquals(expected, onScreen())
            assertEquals(0, layer.changeTo(new, painter).touched)

            layer.changeTo(Ranges.EMPTY, painter)
            assertEmpty(onScreen())
        }
    }
}
