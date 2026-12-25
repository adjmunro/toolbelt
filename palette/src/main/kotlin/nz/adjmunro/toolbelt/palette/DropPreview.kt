package nz.adjmunro.toolbelt.palette

import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBUI
import java.awt.Color
import java.awt.Graphics
import java.awt.Point
import java.awt.Rectangle
import java.awt.Window
import javax.swing.JComponent
import javax.swing.JWindow
import javax.swing.RootPaneContainer
import javax.swing.SwingUtilities

/** Fills the place where something would land, in the colour the IDE uses for that. */
internal class DropPreview {
    private val area = object : JComponent() {
        override fun paintComponent(g: Graphics) {
            g.color = JBUI.CurrentTheme.ToolWindow.DragAndDrop.AREA_BACKGROUND
            g.fillRect(0, 0, width, height)
        }
    }

    /** Null for either hides it. */
    fun show(window: Window?, bounds: Rectangle?) {
        val glass = (window as? RootPaneContainer)?.glassPane as? JComponent
        if (glass == null || bounds == null) return hide()
        if (area.parent !== glass) {
            hide()
            glass.add(area)
        }
        val corner = Point(bounds.location).also { SwingUtilities.convertPointFromScreen(it, glass) }
        area.bounds = Rectangle(corner, bounds.size)
        glass.repaint()
    }

    fun hide() {
        val glass = area.parent ?: return
        glass.remove(area)
        glass.repaint()
    }
}

/** Says what is being dragged, next to the mouse. */
internal class DragLabel(private val title: String) {
    private var window: JWindow? = null

    fun moveTo(at: Point) {
        val window = window ?: JWindow().also {
            it.type = Window.Type.POPUP
            it.focusableWindowState = false
            it.contentPane.add(JBLabel(title).apply { border = JBUI.Borders.compound(JBUI.Borders.customLine(lineColour), JBUI.Borders.empty(6, 12)) })
            it.pack()
            window = it
        }
        window.setLocation(at.x + OFFSET, at.y + OFFSET)
        if (!window.isVisible) window.isVisible = true
    }

    fun dispose() {
        window?.dispose()
        window = null
    }

    private companion object {
        const val OFFSET = 12
        val lineColour: Color get() = JBUI.CurrentTheme.Popup.borderColor(true)
    }
}
