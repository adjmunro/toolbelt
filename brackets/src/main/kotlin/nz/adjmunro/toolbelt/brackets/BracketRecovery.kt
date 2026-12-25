package nz.adjmunro.toolbelt.brackets

import com.intellij.openapi.progress.ProgressManager
import it.unimi.dsi.fastutil.ints.IntArrayList

/**
 * Pairs brackets in a file that isn't balanced, which is any file while someone types in it. Plain stack
 * matching would pair a new `{` with the function's `}`, the function's `{` with the class's, and so
 * recolour the rest of the file until the closing bracket is typed.
 *
 * Indentation says which bracket is the odd one out. It is only trusted for as many brackets as are
 * surplus, so a badly indented file is still paired by its brackets.
 */
internal class BracketRecovery(
    private val roles: List<Role>,
    private val lines: IntArray,
    private val indents: IntArray,
    /** Whether the token is the first thing on its line. */
    private val startsLine: BooleanArray,
) {
    private val partner = IntArray(roles.size) { -1 }
    private val stack = IntArrayList()
    private var steps = 0
    private val surplusOpen = IntArray(BracketKind.entries.size)
    private val surplusClose = IntArray(BracketKind.entries.size)

    /** The partner of each token, or -1 for a bracket that has none. */
    fun match(): IntArray {
        for (role in roles) surplusOpen[role.kind.ordinal] += if (role.opens) 1 else -1
        for (kind in surplusOpen.indices) {
            surplusClose[kind] = maxOf(0, -surplusOpen[kind])
            surplusOpen[kind] = maxOf(0, surplusOpen[kind])
        }
        for (token in roles.indices) {
            countStep()
            if (roles[token].opens) {
                dropOpenersLeftBehind(token)
                stack.push(token)
            } else {
                close(token)
            }
        }
        return partner
    }

    /** Code that starts a line no deeper than an earlier opener's line can't be inside that opener. */
    private fun dropOpenersLeftBehind(token: Int) {
        while (!stack.isEmpty) {
            val top = stack.topInt()
            val firstOnLine = token == 0 || lines[token - 1] != lines[token]
            if (!firstOnLine || lines[top] == lines[token] || indents[top] < indents[token] || !spendOpen(top)) return
            stack.popInt()
        }
    }

    private fun close(token: Int) {
        var at = findOpener(token, stack.size - 1)
        if (at < 0) return
        if (startsLine[token]) {
            while (indents[stack.getInt(at)] > indents[token]) {
                val outer = findOpener(token, at - 1)
                if (outer < 0 || !spendOpen(stack.getInt(at))) break
                at = outer
            }
        }
        val opener = stack.getInt(at)
        if (startsLine[token] && indents[opener] < indents[token] && spendClose(token)) return
        partner[opener] = token
        partner[token] = opener
        stack.size(at)
    }

    /** The nearest opener of the same kind. Only a curly bracket may close over an open curly bracket. */
    private fun findOpener(token: Int, from: Int): Int {
        for (at in from downTo 0) {
            countStep()
            val kind = roles[stack.getInt(at)].kind
            if (kind == roles[token].kind) return at
            if (kind == BracketKind.CURLY) return -1
        }
        return -1
    }

    /** Counts the search for openers too. In hostile input that is where the time goes. */
    private fun countStep() {
        if (++steps and 0x3FF == 0) ProgressManager.checkCanceled()
    }

    private fun spendOpen(token: Int): Boolean = spend(surplusOpen, token)

    private fun spendClose(token: Int): Boolean = spend(surplusClose, token)

    private fun spend(surplus: IntArray, token: Int): Boolean {
        val kind = roles[token].kind.ordinal
        if (surplus[kind] == 0) return false
        surplus[kind]--
        return true
    }
}
