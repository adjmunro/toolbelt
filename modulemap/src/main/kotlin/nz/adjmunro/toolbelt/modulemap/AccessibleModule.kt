package nz.adjmunro.toolbelt.modulemap

import java.awt.Color
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Font
import java.awt.FontMetrics
import java.awt.Point
import java.awt.Rectangle
import java.awt.event.FocusListener
import java.util.Locale
import javax.accessibility.Accessible
import javax.accessibility.AccessibleAction
import javax.accessibility.AccessibleComponent
import javax.accessibility.AccessibleContext
import javax.accessibility.AccessibleRole
import javax.accessibility.AccessibleState
import javax.accessibility.AccessibleStateSet
import kotlin.math.roundToInt

/** A box as a screen reader sees it. There is no component for it, so everything has to be said here. */
internal class AccessibleModule(private val canvas: MapCanvas, drawing: MapDrawing, private val index: Int) :
    AccessibleContext(), Accessible, AccessibleComponent, AccessibleAction {
    private val drawn = drawing.modules[index]

    init {
        val arrows = drawing.arrowsOf[index]
        val needs = arrows.count { it.from == index }
        accessibleName = drawn.module.label
        accessibleDescription = "depends on $needs, used by ${arrows.size - needs}"
        accessibleParent = canvas
    }

    override fun getAccessibleContext(): AccessibleContext = this
    override fun getAccessibleRole(): AccessibleRole = AccessibleRole.LABEL
    override fun getAccessibleIndexInParent(): Int = index
    override fun getAccessibleChildrenCount(): Int = 0
    override fun getAccessibleChild(i: Int): Accessible? = null
    override fun getLocale(): Locale = canvas.locale
    override fun getAccessibleComponent(): AccessibleComponent = this
    override fun getAccessibleAction(): AccessibleAction = this

    override fun getAccessibleStateSet() = AccessibleStateSet().apply {
        for (state in listOf(AccessibleState.ENABLED, AccessibleState.VISIBLE, AccessibleState.FOCUSABLE, AccessibleState.SELECTABLE)) add(state)
        if (isShowing) add(AccessibleState.SHOWING)
        if (canvas.selected == drawn.module.key) {
            add(AccessibleState.SELECTED)
            if (canvas.hasFocus()) add(AccessibleState.FOCUSED)
        }
    }

    override fun getAccessibleActionCount(): Int = 1
    override fun getAccessibleActionDescription(i: Int): String = "Open build file"
    override fun doAccessibleAction(i: Int): Boolean {
        canvas.select(index, isScrolling = true)
        canvas.onOpen(drawn.module, true)
        return true
    }

    override fun getBounds(): Rectangle = canvas.view.toScreen(drawn.box).let { Rectangle(it.x.roundToInt(), it.y.roundToInt(), it.width.roundToInt(), it.height.roundToInt()) }
    override fun getLocation(): Point = bounds.location
    override fun getSize(): Dimension = bounds.size
    override fun getLocationOnScreen(): Point? = if (canvas.isShowing) canvas.locationOnScreen.also { it.translate(location.x, location.y) } else null
    override fun contains(p: Point): Boolean = Rectangle(size).contains(p)
    override fun isShowing(): Boolean = canvas.isShowing && bounds.intersects(Rectangle(canvas.size))
    override fun isVisible(): Boolean = true
    override fun isEnabled(): Boolean = true
    override fun isFocusTraversable(): Boolean = true
    override fun requestFocus() {
        canvas.requestFocusInWindow()
        canvas.select(index, isScrolling = true)
    }
    override fun getAccessibleAt(p: Point): Accessible? = null
    override fun getBackground(): Color = MapColors.tint(drawn.tint).fill
    override fun getForeground(): Color = MapColors.text
    override fun getFont(): Font = canvas.drawing.options.font
    override fun getFontMetrics(f: Font): FontMetrics = canvas.getFontMetrics(f)
    override fun getCursor(): Cursor = canvas.cursor

    // The map decides about these.
    override fun setBackground(c: Color?) = Unit
    override fun setForeground(c: Color?) = Unit
    override fun setCursor(cursor: Cursor?) = Unit
    override fun setFont(f: Font?) = Unit
    override fun setEnabled(b: Boolean) = Unit
    override fun setVisible(b: Boolean) = Unit
    override fun setLocation(p: Point?) = Unit
    override fun setBounds(r: Rectangle?) = Unit
    override fun setSize(d: Dimension?) = Unit
    override fun addFocusListener(l: FocusListener?) = Unit
    override fun removeFocusListener(l: FocusListener?) = Unit
}
