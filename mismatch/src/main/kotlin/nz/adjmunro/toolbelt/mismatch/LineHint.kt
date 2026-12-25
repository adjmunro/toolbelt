package nz.adjmunro.toolbelt.mismatch

import com.intellij.openapi.editor.Document
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.text.HtmlBuilder
import com.intellij.openapi.util.text.HtmlChunk

/** Everything there is to say at the end of one line. */
data class LineHint(
    /** The end of the line. */
    val offset: Int,
    val segments: List<Segment>,
    val tooltip: String,
    /** The expressions at fault. */
    val ranges: List<TextRange>,
) {
    companion object {
        fun of(mismatches: List<Mismatch>, document: Document, settings: MismatchSettings.Data): List<LineHint> = mismatches
            .filter { settings.nullability || it.diff.leaves.any { leaf -> leaf !is NullabilityDiffers } }
            .groupBy { document.getLineNumber(it.anchor.coerceAtMost(document.textLength)) }
            .map { (line, found) -> of(line, found.sortedBy { it.range.startOffset }, document, settings) }

        private fun of(line: Int, mismatches: List<Mismatch>, document: Document, settings: MismatchSettings.Data): LineHint {
            return LineHint(
                offset = document.getLineEndOffset(line),
                segments = write(mismatches, settings).filter { it.text.isNotEmpty() },
                tooltip = tooltip(mismatches),
                ranges = mismatches.map { it.range },
            )
        }

        /** As many hints as fit, in the order of the code, and a count of the others. */
        private fun write(mismatches: List<Mismatch>, settings: MismatchSettings.Data): List<Segment> {
            for (count in mismatches.size downTo 1) {
                if (mismatches.size == 1) break
                val others = others(mismatches.size - count)
                val labels = mismatches.take(count).mapIndexed { i, it -> context((if (i > 0) " · " else "") + it.label + ": ") }
                val room = settings.maxLength - others.text.length - labels.sumOf { it.text.length }
                val hints = share(mismatches.take(count), room, settings) ?: continue
                return labels.zip(hints).flatMap { (label, hint) -> listOf(label) + hint } + others
            }
            // A single hint needs no label, and the shortest setting has no room for one.
            val others = others(mismatches.size - 1)
            return HintText(settings.maxLength - others.text.length, settings.nameParameters).write(mismatches.first().diff) + others
        }

        private fun others(count: Int) = context(if (count > 0) " and $count more" else "")

        /** Fits the hints into [room] characters, or gives null if one of them would be left with too little to be of use. */
        private fun share(mismatches: List<Mismatch>, room: Int, settings: MismatchSettings.Data): List<List<Segment>>? {
            val hints = mismatches.map { HintText(Int.MAX_VALUE, settings.nameParameters).write(it.diff) }.toMutableList()
            var left = room
            // The shortest first, so that the longer ones get what it leaves.
            hints.indices.sortedBy { hints[it].plainText.length }.forEachIndexed { done, i ->
                val length = left / (hints.size - done)
                if (hints[i].plainText.length > length) {
                    if (length < LEAST) return null
                    hints[i] = HintText(length, settings.nameParameters).write(mismatches[i].diff)
                }
                left -= hints[i].plainText.length
            }
            return hints
        }

        /** `needs Custo…, got Suppl…`. Any shorter and a count says as much. */
        private const val LEAST = 24

        private fun tooltip(mismatches: List<Mismatch>): String {
            val html = HtmlBuilder()
            for (mismatch in mismatches) {
                val table = HtmlBuilder()
                if (mismatches.size > 1) {
                    table.append(HtmlChunk.tag("tr").child(HtmlChunk.tag("td").attr("colspan", 2).child(HtmlChunk.text(mismatch.label).code())))
                }
                table.append(row("Needs", mismatch.fullExpected)).append(row("Got", mismatch.fullActual))
                html.append(table.wrapWith("table"))
            }
            return html.wrapWithHtmlBody().toString()
        }

        private fun row(title: String, type: String): HtmlChunk = HtmlChunk.tag("tr").children(
            HtmlChunk.tag("td").attr("valign", "top").child(HtmlChunk.text(title)),
            HtmlChunk.tag("td").child(HtmlChunk.text(type).code()),
        )
    }
}
