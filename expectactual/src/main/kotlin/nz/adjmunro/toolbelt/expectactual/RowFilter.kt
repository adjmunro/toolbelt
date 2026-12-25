package nz.adjmunro.toolbelt.expectactual

/** The tool window's filters. A null [gradleProject] means every module. */
data class RowFilter(val name: String = "", val gradleProject: String? = null, val missingOnly: Boolean = false) {
    fun apply(rows: List<ExpectRow>): List<ExpectRow> = rows.filter { row ->
        (name.isBlank() || row.label.contains(name.trim(), ignoreCase = true)) &&
            (gradleProject == null || row.gradleProject == gradleProject) &&
            (!missingOnly || row.isMissing)
    }
}

/** The columns the rows need, by name. */
internal fun targetsOf(rows: List<ExpectRow>): List<String> = rows.flatMapTo(sortedSetOf()) { it.cells.keys }.toList()
