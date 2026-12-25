package nz.adjmunro.toolbelt.mismatch

import com.intellij.openapi.util.TextRange

/** One type error. Holds no PSI and nothing from the analysis session, so it can go to the EDT. */
data class Mismatch(
    /** The expression at fault. When its text goes, so does the hint. */
    val range: TextRange,
    /** The hint goes at the end of the line this offset is on. */
    val anchor: Int,
    /** A few characters of the expression, to tell two hints on one line apart. */
    val label: String,
    val diff: Diff,
    /** Both types in full, for the tooltip. */
    val fullExpected: String,
    val fullActual: String,
)
