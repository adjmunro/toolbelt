package nz.adjmunro.toolbelt.modulemap

import com.intellij.ui.ColorUtil
import com.intellij.ui.JBColor
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.Color

/** The theme's own colours, except for the tints. A theme has too few of those to tell more than a handful of groups apart. */
internal object MapColors {
    class Tint(val fill: Color, val border: Color)

    private val tints = listOf(
        Tint(JBColor(0xE1ECFE, 0x2B3A55), JBColor(0xA9C4F5, 0x4F6EA3)),
        Tint(JBColor(0xDFF3E3, 0x2A4431), JBColor(0x93CDA0, 0x4F805D)),
        Tint(JBColor(0xFCE8D2, 0x4C3926), JBColor(0xE8B47A, 0x916B43)),
        Tint(JBColor(0xEBE3FB, 0x3C3255), JBColor(0xBFA8EE, 0x7360A3)),
        Tint(JBColor(0xD8F1F1, 0x224346), JBColor(0x86CACA, 0x437E83)),
        Tint(JBColor(0xF8F0C5, 0x474021), JBColor(0xD6C464, 0x85783A)),
        Tint(JBColor(0xFBE1EA, 0x4E2D3B), JBColor(0xECA0B9, 0x93536C)),
        Tint(JBColor(0xE9F2CF, 0x3A4325), JBColor(0xB5CB76, 0x6E8143)),
    )
    private val plain = Tint(JBColor(0xF2F3F5, 0x33363B), JBColor(0xC4C7D1, 0x565A62))

    val TINTS = tints.size

    fun tint(number: Int?): Tint = number?.let(tints::get) ?: plain

    val background: Color get() = JBUI.CurrentTheme.ToolWindow.background()
    val text: Color get() = UIUtil.getLabelForeground()
    val arrow: Color get() = ColorUtil.mix(background, UIUtil.getLabelForeground(), 0.42)
    val accent: Color get() = JBUI.CurrentTheme.Focus.focusColor()

    /** For whatever isn't connected to the module in question. */
    fun faded(color: Color): Color = ColorUtil.mix(background, color, 0.32)
}
