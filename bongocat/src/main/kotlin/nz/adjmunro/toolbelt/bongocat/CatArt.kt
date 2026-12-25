package nz.adjmunro.toolbelt.bongocat

import com.intellij.util.ui.ImageUtil
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.geom.AffineTransform
import java.awt.image.BufferedImage
import java.io.IOException
import javax.imageio.ImageIO
import kotlin.math.roundToInt

/** The four pictures. Read once off the EDT, then drawn on it. */
internal class CatArt private constructor(private val originals: Map<Frame, BufferedImage>) {
    private val resized = HashMap<Frame, BufferedImage>()

    /**
     * Draws [frame], [scale] times [width] by [height], sharp at the screen's own resolution. [largest] is how many
     * times bigger the same picture will get, so one prepared copy serves the whole BAM effect.
     */
    fun draw(g: Graphics2D, frame: Frame, x: Double, y: Double, width: Int, height: Int, scale: Float, largest: Float) {
        val original = originals.getValue(frame)
        val pixelsWide = (width * largest * g.transform.scaleX).roundToInt().coerceIn(1, original.width)
        val pixelsHigh = (height * largest * g.transform.scaleY).roundToInt().coerceIn(1, original.height)
        val image = resized[frame]?.takeIf { it.width == pixelsWide && it.height == pixelsHigh }
            // This averages all the pixels. Letting drawImage shrink the original this far leaves jagged lines.
            ?: ImageUtil.toBufferedImage(ImageUtil.scaleImage(original, pixelsWide, pixelsHigh)).also { resized[frame] = it }
        val place = AffineTransform.getTranslateInstance(x, y)
        place.scale(width * scale.toDouble() / image.width, height * scale.toDouble() / image.height)
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        g.drawImage(image, place, null)
    }

    companion object {
        fun load(): CatArt = CatArt(Frame.entries.associateWith { frame ->
            val stream = CatArt::class.java.getResourceAsStream(frame.file) ?: throw IOException("${frame.file} is missing")
            stream.use(ImageIO::read)
        })
    }
}
