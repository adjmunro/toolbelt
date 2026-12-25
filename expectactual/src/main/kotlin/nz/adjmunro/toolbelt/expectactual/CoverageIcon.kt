package nz.adjmunro.toolbelt.expectactual

import com.intellij.ui.JBColor
import com.intellij.ui.scale.JBUIScale
import com.intellij.util.ui.GraphicsUtil
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Component
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.geom.Arc2D
import java.awt.geom.Ellipse2D
import java.awt.geom.Path2D
import javax.swing.Icon

/** A ring filled by the share of targets covered. The full ring has a tick, so colour isn't the only sign. */
internal data class CoverageIcon(private val covered: Int, private val total: Int) : Icon {
    override fun getIconWidth(): Int = JBUIScale.scale(SIZE)
    override fun getIconHeight(): Int = JBUIScale.scale(SIZE)

    override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
        val g2 = g.create() as Graphics2D
        try {
            GraphicsUtil.setupAAPainting(g2)
            g2.translate(x, y)
            g2.scale(iconWidth / SIZE.toDouble(), iconHeight / SIZE.toDouble())
            g2.stroke = BasicStroke(1.6f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND)
            val ring = Ellipse2D.Double(1.5, 1.5, 9.0, 9.0)
            when {
                total == 0 -> {
                    g2.color = TRACK
                    g2.draw(ring)
                }
                covered >= total -> {
                    g2.color = FULL
                    g2.draw(ring)
                    g2.stroke = BasicStroke(1.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                    g2.draw(Path2D.Double().apply {
                        moveTo(4.0, 6.1)
                        lineTo(5.5, 7.5)
                        lineTo(8.1, 4.6)
                    })
                }
                else -> {
                    g2.color = MISSING
                    g2.draw(ring)
                    val sweep = 360.0 * covered / total
                    g2.color = FULL
                    g2.draw(Arc2D.Double(ring.bounds2D, 90.0, -sweep, Arc2D.OPEN))
                }
            }
        } finally {
            g2.dispose()
        }
    }

    private companion object {
        const val SIZE = 12
        val FULL: Color = JBColor(0x208A3C, 0x5FAD65)
        val MISSING: Color = JBColor(0xE55765, 0xDB5C5C)
        val TRACK: Color = JBColor(0xA8ADBD, 0x6F737A)
    }
}
