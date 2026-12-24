package dev.toolbelt.mismatch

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
            .filter { settings.nullability || it.diff !is NullabilityDiffers && !it.diff.leaves.all { leaf -> leaf is NullabilityDiffers } }
            .groupBy { document.getLineNumber(it.anchor.coerceAtMost(document.textLength)) }
            .map { (line, found) -> of(line, found.sortedBy { it.range.startOffset }, document, settings) }

        private fun of(line: Int, mismatches: List<Mismatch>, document: Document, settings: MismatchSettings.Data): LineHint {
            // Each hint gets a fair share of the line, but never so little that it says nothing.
            val room = (settings.maxLength / mismatches.size).coerceAtLeast(MismatchSettings.LENGTHS.first)
            val segments = mismatches.flatMapIndexed { i, mismatch ->
                val label = if (mismatches.size > 1) (if (i > 0) " · " else "") + mismatch.label + ": " else ""
                listOf(Segment(label, Segment.Role.CONTEXT)) + HintText(room, settings.nameParameters).write(mismatch.diff)
            }
            return LineHint(
                offset = document.getLineEndOffset(line),
                segments = segments.filter { it.text.isNotEmpty() },
                tooltip = tooltip(mismatches),
                ranges = mismatches.map { it.range },
            )
        }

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
