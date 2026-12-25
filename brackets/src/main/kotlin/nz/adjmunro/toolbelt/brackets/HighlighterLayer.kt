package nz.adjmunro.toolbelt.brackets

import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.progress.ProcessCanceledException

/**
 * The highlighters shown for a [Ranges]. Moving to a new version only touches what differs, because the
 * editor already moves highlighters along with the text around them.
 */
class HighlighterLayer private constructor(private val shown: Array<RangeHighlighter>, private val styles: IntArray) {
    interface Painter {
        fun create(start: Int, end: Int, style: Int): RangeHighlighter

        /** Returns the highlighter to use from now on. Changing it in place avoids a frame without either. */
        fun restyle(highlighter: RangeHighlighter, style: Int): RangeHighlighter

        fun remove(highlighter: RangeHighlighter)
    }

    /** [layer] matches the target unless [cancelled] is set. Then it holds whatever is on screen. */
    class Result(val layer: HighlighterLayer, val cancelled: ProcessCanceledException?, val touched: Int)

    val size: Int get() = shown.size

    operator fun get(index: Int): RangeHighlighter = shown[index]

    /**
     * Needs a read action or the EDT, so that the text holds still. [checkCancelled] may throw to give way
     * to a keystroke. The work done so far is kept, and the next call goes on from there.
     */
    fun changeTo(target: Ranges, painter: Painter, checkCancelled: () -> Unit = {}): Result {
        val next = arrayOfNulls<RangeHighlighter>(target.size)
        val stale = ArrayList<Int>()
        val restyled = ArrayList<Int>()
        match(target, next, stale, restyled)

        val shownStyles = target.styles.copyOf()
        for (index in restyled) shownStyles[index] = -1
        var removed = 0
        var touched = 0
        fun step() {
            if (++touched % CANCEL_CHECK_STEP == 0) checkCancelled()
        }
        try {
            for (index in restyled) {
                step()
                next[index] = painter.restyle(next[index]!!, target.styles[index])
                shownStyles[index] = target.styles[index]
            }
            for (index in next.indices) {
                if (next[index] != null) continue
                step()
                next[index] = painter.create(target.starts[index], target.ends[index], target.styles[index])
            }
            while (removed < stale.size) {
                step()
                painter.remove(shown[stale[removed++]])
            }
        } catch (e: ProcessCanceledException) {
            val left = next.indices.filter { next[it] != null }.map { next[it]!! to shownStyles[it] } +
                stale.drop(removed).map { shown[it] to styles[it] }
            val sorted = left.sortedBy { it.first.startOffset }
            return Result(HighlighterLayer(Array(sorted.size) { sorted[it].first }, IntArray(sorted.size) { sorted[it].second }), e, touched)
        }
        if (touched == 0) return Result(this, null, 0)
        return Result(HighlighterLayer(Array(next.size) { next[it]!! }, target.styles), null, touched)
    }

    /** Both sides are sorted by offset, so one pass over each finds the highlighters to keep. */
    private fun match(target: Ranges, next: Array<RangeHighlighter?>, stale: MutableList<Int>, restyled: MutableList<Int>) {
        var at = 0
        for (index in shown.indices) {
            val highlighter = shown[index]
            val start = if (highlighter.isValid) highlighter.startOffset else -1
            while (start >= 0 && at < target.size && target.starts[at] < start) at++
            if (start < 0 || at == target.size || target.starts[at] != start || target.ends[at] != highlighter.endOffset) {
                stale += index
                continue
            }
            next[at] = highlighter
            if (styles[index] != target.styles[at]) restyled += at
            at++
        }
    }

    companion object {
        private const val CANCEL_CHECK_STEP = 128

        val EMPTY = HighlighterLayer(emptyArray(), IntArray(0))
    }
}
