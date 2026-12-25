package nz.adjmunro.toolbelt.diffbase

import com.intellij.diff.comparison.ComparisonManager
import com.intellij.diff.comparison.ComparisonPolicy
import com.intellij.diff.comparison.DiffTooBigException
import com.intellij.diff.fragments.LineFragment
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.util.TextRange

/**
 * One difference. [lines] are in the document and empty for a pure deletion, which then sits above
 * `lines.first`. [baseLines] are in the base and empty for a pure addition.
 */
data class Difference(val lines: LineRange, val baseLines: LineRange, val styles: List<LineStyle>, val old: List<OldLine>)

data class LineRange(val first: Int, val end: Int) {
    val isEmpty: Boolean get() = first == end
    val count: Int get() = end - first
}

/** How to show one line of the document. [words] are offsets in the document. */
data class LineStyle(val isNew: Boolean, val words: List<TextRange>)

/** A line that only the base has. [start] is its offset in the base, [words] are offsets within [text]. */
data class OldLine(val text: String, val start: Int, val words: List<TextRange>)

object LineDiff {
    /**
     * Compares the live text with the base. [base] is null for a file the base doesn't have.
     * Returns null when the two are too different to line up in reasonable time.
     */
    fun compute(base: CharSequence?, current: CharSequence, indicator: ProgressIndicator): List<Difference>? {
        val lines = Lines(current)
        if (base.isNullOrEmpty()) return if (current.isEmpty()) emptyList() else listOf(allNew(lines))
        val baseLines = Lines(base)
        if (current.isEmpty()) return listOf(allDeleted(baseLines))
        val fragments = try {
            compare(base, current, indicator)
        } catch (_: DiffTooBigException) {
            return null
        }
        return fragments.map { difference(it, baseLines, lines) }
    }

    private fun compare(base: CharSequence, current: CharSequence, indicator: ProgressIndicator): List<LineFragment> {
        val manager = ComparisonManager.getInstance()
        return try {
            manager.compareLinesInner(base, current, ComparisonPolicy.DEFAULT, indicator)
        } catch (_: DiffTooBigException) {
            // Words cost more than lines. Without them the lines still show.
            manager.compareLines(base, current, ComparisonPolicy.DEFAULT, indicator)
        }
    }

    private fun difference(fragment: LineFragment, base: Lines, current: Lines): Difference {
        val allLines = LineRange(fragment.startLine2, fragment.endLine2)
        val allBaseLines = LineRange(fragment.startLine1, fragment.endLine1)
        val lines = current.withoutLastBreak(allLines, allBaseLines)
        val baseLines = base.withoutLastBreak(allBaseLines, allLines)
        val inner = fragment.innerFragments
        val words = inner?.map { TextRange(fragment.startOffset2 + it.startOffset2, fragment.startOffset2 + it.endOffset2) }
        val baseWords = inner?.map { TextRange(fragment.startOffset1 + it.startOffset1, fragment.startOffset1 + it.endOffset1) }
        val styles = (lines.first until lines.end).map { line ->
            val range = current.range(line)
            val changed = words?.let { within(it, range, current.text) }.orEmpty()
            if (baseLines.isEmpty || words == null || coversAll(changed, range, current.text)) LineStyle(true, emptyList())
            else LineStyle(false, changed)
        }
        val old = (baseLines.first until baseLines.end).map { line ->
            val range = base.range(line)
            val changed = baseWords?.let { within(it, range, base.text) }.orEmpty()
            val shown = if (lines.isEmpty || coversAll(changed, range, base.text)) emptyList() else changed
            OldLine(base.text(range), range.startOffset, shown.map { it.shiftLeft(range.startOffset) })
        }
        return Difference(lines, baseLines, styles, old)
    }

    /** The parts of [ranges] in one line. The indentation before a changed word only counts when nothing else changed. */
    private fun within(ranges: List<TextRange>, line: TextRange, text: CharSequence): List<TextRange> {
        val indentEnd = (line.startOffset until line.endOffset).find { !text[it].isWhitespace() } ?: line.endOffset
        return ranges.mapNotNull { it.intersection(line) }.filter { !it.isEmpty }
            .map { if (it.startOffset < indentEnd && it.endOffset > indentEnd) TextRange(indentEnd, it.endOffset) else it }
    }

    /** A line with nothing in common with the other side is a new line, however the two were paired up. */
    private fun coversAll(ranges: List<TextRange>, line: TextRange, text: CharSequence): Boolean {
        var next = 0
        var sawText = false
        for (offset in line.startOffset until line.endOffset) {
            if (text[offset].isWhitespace()) continue
            while (next < ranges.size && ranges[next].endOffset <= offset) next++
            if (next == ranges.size || ranges[next].startOffset > offset) return false
            sawText = true
        }
        return sawText
    }

    private fun allNew(lines: Lines): Difference {
        val count = lines.countWithoutLastBreak
        return Difference(LineRange(0, count), LineRange(0, 0), List(count) { LineStyle(true, emptyList()) }, emptyList())
    }

    private fun allDeleted(base: Lines): Difference {
        val old = List(base.countWithoutLastBreak) { base.range(it).let { range -> OldLine(base.text(range), range.startOffset, emptyList()) } }
        return Difference(LineRange(0, 0), LineRange(0, old.size), emptyList(), old)
    }

    /** Splits like a document does: text ending in a line break has one more, empty line. */
    private class Lines(val text: CharSequence) {
        private val starts = ArrayList<Int>().apply {
            add(0)
            for (i in text.indices) if (text[i] == '\n') add(i + 1)
        }

        /** Nobody counts the empty line after the last line break as a line of the file. */
        val countWithoutLastBreak: Int get() = if (starts.size > 1 && starts.last() == text.length) starts.size - 1 else starts.size

        /** Leaves that empty line out of [range], unless the line break is all there is to show. */
        fun withoutLastBreak(range: LineRange, other: LineRange): LineRange =
            if (range.end > countWithoutLastBreak && (range.count > 1 || other.count > 0 && !range.isEmpty)) range.copy(end = range.end - 1) else range

        fun range(line: Int): TextRange =
            TextRange(starts[line], if (line + 1 < starts.size) starts[line + 1] - 1 else text.length)

        fun text(range: TextRange): String = text.subSequence(range.startOffset, range.endOffset).toString()
    }
}
