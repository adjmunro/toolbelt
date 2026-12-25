package nz.adjmunro.toolbelt.expectactual

/**
 * The filtered view as compact Markdown for a coding agent: one line per declaration with its signature,
 * where it is, and which targets lack an actual.
 */
internal object MarkdownExport {
    fun render(visible: List<ExpectRow>, total: Int, filter: RowFilter): String = buildString {
        append("# Kotlin expect declarations and missing actuals\n\n")
        append(visible.size).append(" of ").append(total).append(" shown")
        val filters = listOfNotNull(
            filter.name.trim().ifEmpty { null }?.let { "name contains ${code(it)}" },
            filter.gradleProject?.let { "module ${code(it)}" },
            "missing only".takeIf { filter.missingOnly },
        )
        if (filters.isNotEmpty()) append(", filtered by ").append(filters.joinToString(", "))
        append(".\n")

        for ((gradleProject, rows) in visible.groupBy { it.gradleProject }.toSortedMap()) {
            append("\n## ").append(gradleProject).append("\n\nTargets: ").append(targetsOf(rows).joinToString(", ")).append("\n\n")
            for (row in rows) {
                append("- ").append(code(row.signature)).append(' ')
                // A member has no `expect` of its own, so its signature means little without its class.
                row.owner?.let { append("in ").append(code(it)).append(' ') }
                append(row.path).append(':').append(row.line)
                append(if (row.isMissing) ", missing: " + row.missingTargets.joinToString(", ") else ", complete")
                append('\n')
            }
        }
    }

    /** Kotlin names can contain backticks, which would end a plain code span early. */
    private fun code(text: String): String = if ('`' in text) "`` $text ``" else "`$text`"
}
