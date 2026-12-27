package nz.adjmunro.toolbelt.verticalmap.picture

import com.intellij.ui.ColorUtil
import com.intellij.util.ui.JBUI
import nz.adjmunro.toolbelt.canvas.MapColors
import java.awt.Color

/** The colours of text. How well one can be read depends on what it is on, and a map has a dozen of those in either theme. */
internal class Ink {
    private val known = HashMap<Triple<ItemKind, Color, Boolean>, Color>()

    /** For the text of a line, on a box of the colour [on]. What [isLink] can be clicked and doesn't look like it otherwise. */
    fun of(kind: ItemKind, on: Color, isFaded: Boolean, isLink: Boolean = false): Color = known.getOrPut(Triple(if (isLink) ItemKind.MORE else kind, on, isFaded)) {
        val full = when {
            isLink -> mixUntil(JBUI.CurrentTheme.Link.Foreground.ENABLED, MapColors.text, 0.0, on, CONTRAST)
            kind == ItemKind.BOX || kind == ItemKind.FUNCTION || kind == ItemKind.DATA -> MapColors.text
            // Whatever isn't a name in the code is a little weaker.
            else -> mixUntil(MapColors.background, MapColors.text, SECONDARY, on, CONTRAST)
        }
        if (isFaded) mixUntil(on, full, 0.0, on, FADED_CONTRAST) else full
    }

    /** The first colour on the way from [from] to [to], after [least] of it, that has enough contrast. */
    private fun mixUntil(from: Color, to: Color, least: Double, on: Color, contrast: Double): Color =
        generateSequence(least) { it + 0.03 }.takeWhile { it < 1 }.map { ColorUtil.mix(from, to, it) }.firstOrNull { ColorUtil.calculateContrastRatio(it, on) >= contrast } ?: to

    companion object {
        /** What the accessibility guidelines ask for in small text. */
        const val CONTRAST = 4.5

        /** Weak enough to stay behind, and strong enough to read what else there is. */
        const val FADED_CONTRAST = 3.0
        const val SECONDARY = 0.62
    }
}
