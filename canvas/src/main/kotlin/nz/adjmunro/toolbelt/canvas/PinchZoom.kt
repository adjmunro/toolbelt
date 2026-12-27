package nz.adjmunro.toolbelt.canvas

import com.intellij.ui.components.Magnificator
import com.intellij.ui.components.ZoomableViewport
import java.awt.Point
import javax.swing.SwingUtilities

/**
 * Pinches on a [canvas], for the component that it is directly in to hand on with `ZoomableViewport by PinchZoom(canvas)`.
 * The IDE only asks what is around the component under the pointer, never that component itself, so a canvas can't do it.
 */
class PinchZoom(private val canvas: ItemCanvas<*, *>) : ZoomableViewport {
    private var at = Point()
    private var from = MapView()

    override fun getMagnificator(): Magnificator = Magnificator { _, at -> at }

    override fun magnificationStarted(at: Point) {
        this.at = SwingUtilities.convertPoint(canvas.parent, at, canvas)
        from = canvas.view
    }

    override fun magnify(magnification: Double) {
        // Counted from the start of the gesture. As the IDE does it, so that in and out are the same distance.
        val factor = if (magnification < 0) 1 / (1 - magnification) else 1 + magnification
        canvas.zoom(from.scale * factor / canvas.view.scale, at)
    }

    override fun magnificationFinished(magnification: Double) = Unit
}
