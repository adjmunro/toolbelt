package nz.adjmunro.toolbelt.diffbase

import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.util.TextRange
import com.intellij.testFramework.fixtures.BasePlatformTestCase

/** Which lines and words count as new, changed or deleted. */
class LineDiffTest : BasePlatformTestCase() {
    /**
     * One line per line shown: `+` new, `~` changed, `-` old, each with its changed words in brackets.
     * Unchanged lines are left out.
     */
    private fun diff(base: String?, current: String): String {
        val lines = current.split('\n')
        val starts = lines.runningFold(0) { offset, line -> offset + line.length + 1 }
        return LineDiff.compute(base, current, EmptyProgressIndicator())!!.flatMap { difference ->
            difference.old.map { "-${mark(it.text, it.words)}" } + difference.styles.mapIndexed { i, style ->
                val line = difference.lines.first + i
                (if (style.isNew) "+" else "~") + mark(lines[line], style.words.map { it.shiftLeft(starts[line]) })
            }
        }.joinToString("\n")
    }

    private fun mark(text: String, words: List<TextRange>): String =
        words.sortedByDescending { it.startOffset }.fold(text) { all, word -> word.replace(all, "[${word.substring(text)}]") }

    fun `test nothing to show`() {
        assertEquals("", diff("a\nb\n", "a\nb\n"))
        assertEquals("", diff("", ""))
        assertEquals("", diff(null, ""))
    }

    fun `test an added line is new`() {
        assertEquals("+x", diff("a\nb\n", "a\nx\nb\n"))
    }

    fun `test a deleted line`() {
        assertEquals("-b", diff("a\nb\nc\n", "a\nc\n"))
        val difference = LineDiff.compute("a\nb\nc\n", "a\nc\n", EmptyProgressIndicator())!!.single()
        assertEquals(LineRange(1, 1), difference.lines)
    }

    fun `test a changed line shows only the changed words`() {
        assertEquals("-val x = [1]\n~val x = [2]", diff("a\nval x = 1\nb\n", "a\nval x = 2\nb\n"))
    }

    fun `test a word added to a line is no change on the old side`() {
        assertEquals("-call(one)\n~call(one[, two])", diff("a\ncall(one)\n", "a\ncall(one, two)\n"))
    }

    fun `test a line with nothing in common is new, even next to an old one`() {
        assertEquals("-alpha\n+omega(1)", diff("a\nalpha\nb\n", "a\nomega(1)\nb\n"))
    }

    fun `test a new file is all green without the empty last line`() {
        assertEquals("+a\n+b", diff(null, "a\nb\n"))
        assertEquals("+a\n+b", diff("", "a\nb"))
    }

    fun `test an emptied file`() {
        assertEquals("-a\n-b", diff("a\nb\n", ""))
    }

    fun `test a missing line break at the end is a change`() {
        assertFalse(diff("a\nb\n", "a\nb").isEmpty())
    }

    fun `test text typed after the last line break replaces no empty line`() {
        assertEquals("+x", diff("a\n", "a\nx"))
        assertEquals("-x", diff("a\nx", "a\n"))
    }

    fun `test changed indentation is a change with no words lost`() {
        assertEquals("-  a\n~[  ]  a", diff("x\n  a\ny\n", "x\n    a\ny\n"))
    }

    fun `test the indentation before a changed word is left alone`() {
        assertEquals("-    old(x)\n~        [new](x)".replace("old", "[old]"), diff("a\n    old(x)\n", "a\n        new(x)\n"))
    }

    fun `test a cancelled comparison stops`() {
        val indicator = EmptyProgressIndicator().apply { cancel() }
        var isCancelled = false
        try {
            LineDiff.compute("a\n".repeat(100), "b\n".repeat(100), indicator)
        } catch (_: ProcessCanceledException) {
            isCancelled = true
        }
        assertTrue(isCancelled)
    }
}
