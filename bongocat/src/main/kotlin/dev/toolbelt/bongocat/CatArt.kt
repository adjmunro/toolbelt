package dev.toolbelt.bongocat

import com.intellij.util.ui.ImageUtil
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.IOException
import javax.imageio.ImageIO
import kotlin.math.roundToInt

/** The four pictures. Read once off the EDT, then drawn on it. */
internal class CatArt private constructor(private val originals: Map<Frame, BufferedImage>) {
    private val resized = HashMap<Frame, BufferedImage>()

    /** Draws [frame] as wide and high as asked, sharp at the screen's own resolution. */
    fun draw(g: Graphics2D, frame: Frame, x: Int, y: Int, width: Int, height: Int) {
        val original = originals.getValue(frame)
        val image = if (frame == Frame.BAM) {
            // It changes size on every tick, so a prepared copy would never be used twice.
            original
        } else {
            val pixelsWide = (width * g.transform.scaleX).roundToInt().coerceAtLeast(1)
            val pixelsHigh = (height * g.transform.scaleY).roundToInt().coerceAtLeast(1)
            resized[frame]?.takeIf { it.width == pixelsWide && it.height == pixelsHigh }
                // Averages all the pixels. Letting drawImage shrink the picture this far leaves jagged lines.
                ?: ImageUtil.toBufferedImage(ImageUtil.scaleImage(original, pixelsWide, pixelsHigh)).also { resized[frame] = it }
        }
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
        g.drawImage(image, x, y, width, height, null)
    }

    companion object {
        fun load(): CatArt = CatArt(Frame.entries.associateWith { frame ->
            val stream = CatArt::class.java.getResourceAsStream(frame.file) ?: throw IOException("${frame.file} is missing")
            stream.use(ImageIO::read)
        })
    }
}
