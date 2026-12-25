package nz.adjmunro.toolbelt.brackets

import it.unimi.dsi.fastutil.ints.IntArrayList

/** Sorted, non-overlapping ranges with a style each. A style is a depth here. */
class Ranges(val starts: IntArray, val ends: IntArray, val styles: IntArray) {
    val size: Int get() = starts.size

    /** Index of the first range starting at or after [offset]. */
    fun firstFrom(offset: Int): Int = starts.binarySearch(offset).let { if (it >= 0) it else -it - 1 }

    class Builder {
        private val starts = IntArrayList()
        private val ends = IntArrayList()
        private val styles = IntArrayList()

        val size: Int get() = starts.size

        fun add(start: Int, end: Int, style: Int) {
            starts.add(start)
            ends.add(end)
            styles.add(style)
        }

        fun build() = Ranges(starts.toIntArray(), ends.toIntArray(), styles.toIntArray())
    }

    companion object {
        val EMPTY = Ranges(IntArray(0), IntArray(0), IntArray(0))
    }
}

/**
 * Nested scopes in opening order. A caret is inside a scope from the end of its opening bracket to the
 * start of its closing one, both included. Outer bounds include the brackets themselves.
 */
class Scopes(
    val outerStarts: IntArray,
    val outerEnds: IntArray,
    private val innerStarts: IntArray,
    private val innerEnds: IntArray,
    private val parents: IntArray,
) {
    val size: Int get() = outerStarts.size

    /** The innermost scope around [offset], or -1. */
    fun innermostAt(offset: Int): Int {
        val found = innerStarts.binarySearch(offset)
        // Two scopes never share an inner start, because an opening bracket is at least one character.
        var scope = if (found >= 0) found else -found - 2
        while (scope >= 0 && innerEnds[scope] < offset) scope = parents[scope]
        return scope
    }

    fun parent(scope: Int): Int = parents[scope]

    companion object {
        val EMPTY = Scopes(IntArray(0), IntArray(0), IntArray(0), IntArray(0), IntArray(0))
    }
}

/** Everything the editor needs to draw one version of a document. Immutable, built off the EDT. */
class BracketModel(
    /** The document's modification stamp this was built from. The offsets mean nothing for any other. */
    val stamp: Long,
    val brackets: Ranges,
    val scopes: Scopes,
    val guides: Ranges,
    private val guideScopes: Scopes,
    /** Guide index per scope in [guideScopes], or -1. */
    private val guideOfScope: IntArray,
) {
    /** Index into [guides] of the innermost guide around [offset], or -1. */
    fun guideAt(offset: Int): Int {
        var scope = guideScopes.innermostAt(offset)
        while (scope >= 0 && guideOfScope[scope] < 0) scope = guideScopes.parent(scope)
        return if (scope < 0) -1 else guideOfScope[scope]
    }

    companion object {
        fun empty(stamp: Long) =
            BracketModel(stamp, Ranges.EMPTY, Scopes.EMPTY, Ranges.EMPTY, Scopes.EMPTY, IntArray(0))
    }
}
