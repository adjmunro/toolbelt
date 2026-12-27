package nz.adjmunro.toolbelt.canvas

import com.intellij.openapi.util.SystemInfoRt
import com.intellij.ui.popup.PopupOwner
import com.intellij.util.concurrency.AppExecutorUtil
import com.intellij.util.ui.ComponentWithEmptyText
import com.intellij.util.ui.ImageUtil
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.StatusText
import com.intellij.util.ui.UIUtil
import java.awt.Color
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Point
import java.awt.Rectangle
import java.awt.event.ActionEvent
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.MouseWheelEvent
import java.awt.geom.Point2D
import java.awt.image.BufferedImage
import javax.accessibility.Accessible
import javax.accessibility.AccessibleContext
import javax.accessibility.AccessibleRole
import javax.accessibility.AccessibleSelection
import javax.swing.AbstractAction
import javax.swing.JComponent
import javax.swing.KeyStroke
import javax.swing.SwingUtilities
import javax.swing.Timer
import javax.swing.ToolTipManager
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Shows a [Drawing] and lets you move around in it. What the items look like and what they do is up to each map. [title] is
 * what a screen reader calls it. Pinches only reach it through a [PinchZoom].
 */
abstract class ItemCanvas<I : MapItem, D : Drawing<I>>(private val title: String, empty: D) :
    JComponent(), Accessible, ComponentWithEmptyText, PopupOwner {
    var drawing: D = empty
        private set
    var view = MapView()
        private set

    /** The key of the selected item, which can be one that isn't shown right now. */
    var selected: String? = null
        private set
    protected var pointedAt: Int? = null
        private set

    /** Whether everything is in sight because that was asked for, and has to stay so if the size changes. */
    var isFitted = true
        private set

    // What each map decides

    /** What to do with an item at a click, or at Enter. The flag says whether to go to its editor. */
    abstract fun open(item: I, goThere: Boolean)

    /** Everything, all of it [isFaded] if something is to stand out from it. Gives back whether it had to be rough to be [isQuick]. */
    protected abstract fun paintAll(g: Graphics2D, clip: Rectangle, drawing: D, view: MapView, isFaded: Boolean, isQuick: Boolean): Boolean

    /** What stands out from the rest, which is faded: the item at [focused], with what belongs to it. The other one is only selected. */
    protected abstract fun paintFocus(g: Graphics2D, clip: Rectangle, focused: Int, selected: Int?)

    protected abstract fun toolTipFor(item: I): String?

    /** What a screen reader says after the name of the item at [index]. */
    abstract fun describe(index: Int): String?

    /** What Enter does, for a screen reader. Null if it does nothing. */
    abstract fun actionFor(item: I): String?

    /** How much at the top is under something that stays there. */
    protected open val coveredAtTop: Double get() = 0.0

    /** The item that the zoom buttons keep where it is, if the middle of nothing selected is in sight. */
    protected open val home: Int? get() = null

    abstract fun fillOf(item: I): Color

    /** What typing can find. */
    open val searchable: List<Named> get() = drawing.items

    open fun jumpTo(found: Named) {
        drawing.indexOf(found.key)?.let { select(it, isScrolling = true) }
    }

    private val status = object : StatusText(this) {
        override fun isStatusVisible() = drawing.items.isEmpty()
    }

    init {
        isFocusable = true
        isOpaque = true
        ToolTipManager.sharedInstance().registerComponent(this)
        Mouse().let {
            addMouseListener(it)
            addMouseMotionListener(it)
            addMouseWheelListener(it)
        }
        for ((key, direction) in listOf(
            KeyEvent.VK_LEFT to Direction.LEFT, KeyEvent.VK_RIGHT to Direction.RIGHT, KeyEvent.VK_UP to Direction.UP, KeyEvent.VK_DOWN to Direction.DOWN,
        )) onKey(key) { selectNext(direction) }
        onKey(KeyEvent.VK_ENTER) { selectedItem()?.let { open(it, goThere = true) } }
    }

    private fun onKey(code: Int, action: () -> Unit) {
        val stroke = KeyStroke.getKeyStroke(code, 0)
        getInputMap(WHEN_FOCUSED).put(stroke, stroke)
        actionMap.put(stroke, object : AbstractAction() {
            override fun actionPerformed(e: ActionEvent) = action()
        })
    }

    override fun getEmptyText(): StatusText = status

    fun selectedItem(): I? = drawing.indexOf(selected)?.let(drawing.items::get)

    // What is shown

    /** The last one with something in it. The map can be empty for a moment, as when Git changes the branch. */
    private var lastDrawing: D = empty

    /**
     * Puts [newDrawing] on screen. One that was fitted in is fitted in again. Otherwise what was in the middle, or the
     * selected item if that is in sight, stays where it is.
     */
    fun show(newDrawing: D) {
        val anchor = anchorFor(newDrawing)
        drawing = newDrawing
        if (newDrawing.items.isNotEmpty()) lastDrawing = newDrawing
        pointedAt = null
        forgetPictures()
        if (isFitted) fit() else moveTo(
            if (anchor == null) view else view.movedBy((anchor.before.centerX - anchor.after.centerX) * view.scale, (anchor.before.centerY - anchor.after.centerY) * view.scale),
        )
        accessibleMap?.itemsChanged()
        repaint()
    }

    private class Anchor(val before: Bounds, val after: Bounds)

    /** An item that is in both the last drawing and [new]. */
    private fun anchorFor(new: D): Anchor? {
        val (middleX, middleY) = view.toMapX(width / 2.0) to view.toMapY(height / 2.0)
        val stillThere = lastDrawing.items.filter { new.indexOf(it.key) != null }
        val item = stillThere.firstOrNull { it.key == selected && isInSight(it.box) }
            ?: stillThere.minByOrNull { hypot(it.box.centerX - middleX, it.box.centerY - middleY) } ?: return null
        return Anchor(item.box, new.items[new.indexOf(item.key)!!].box)
    }

    protected fun isInSight(box: Bounds): Boolean = view.toScreen(box).let { it.right > 0 && it.x < width && it.bottom > 0 && it.y < height }

    // The view

    fun fit() {
        val map = drawing.bounds
        if (map == null || width == 0 || height == 0) {
            isFitted = true
            return
        }
        moveTo(MapView.fitting(map, width, height, JBUI.scale(MARGIN)), isFitted = true)
    }

    /** Whether the view has only just changed, and probably will again. Then speed matters more than smooth lines. */
    private var isMoving = false
    private val rest = Timer(REST_MILLIS) {
        isMoving = false
        repaint()
    }.apply { isRepeats = false }

    override fun removeNotify() {
        super.removeNotify()
        rest.stop()
        isMoving = false
        // The pointer can be anywhere by the time it is back.
        pointedAt = null
        forgetPictures()
    }

    fun moveTo(newView: MapView, isFitted: Boolean = false) {
        this.isFitted = isFitted
        // Squeezed to nothing, as when a tool window next to it is made as big as it gets, there is no sight to keep it in.
        val kept = drawing.bounds?.takeIf { width > 0 && height > 0 }?.let { newView.keptInSight(it, width, height) } ?: newView
        if (kept == view) return
        view = kept
        forgetPictures()
        isMoving = true
        rest.restart()
        repaint()
    }

    fun zoom(factor: Double, at: Point) {
        if (drawing.bounds != null) moveTo(view.scaledTo(limited(view.scale * factor), at))
    }

    private fun limited(scale: Double): Double {
        val map = drawing.bounds ?: return view.scale
        // A big map fitted in can be smaller than what is useful, and from there you can only zoom in. The window may have
        // grown since, and then zooming out mustn't zoom in.
        val smallest = minOf(MapView.SMALLEST, MapView.fitting(map, width, height, JBUI.scale(MARGIN)).scale, view.scale)
        return scale.coerceIn(smallest, MapView.LARGEST)
    }

    // The buttons

    fun canZoom(step: Zoom): Boolean =
        // With no width or height there is nothing to see, and moving would stop a fitted map from fitting again.
        drawing.items.isNotEmpty() && width > 0 && height > 0 && abs(scaleAfter(step) - view.scale) > ROUNDING * view.scale

    private fun scaleAfter(step: Zoom): Double {
        val wanted = when (step) {
            Zoom.OUT -> view.scale / BUTTON_STEP
            Zoom.IN -> view.scale * BUTTON_STEP
            Zoom.ACTUAL_SIZE -> 1.0
        }
        // Back at 100% after a step each way it has to be exactly that, or the button for it wouldn't go grey.
        return if (abs(wanted - 1) < ROUNDING) 1.0 else limited(wanted)
    }

    /**
     * Zooms about the selected item if its middle is in sight, or else about [home], or else about the middle. Less than that
     * would let a sliver at the edge take what you were looking at out of the window. From far out the middle can be between
     * the items, with nothing but background around it, so then it is about the nearest one.
     */
    fun zoom(step: Zoom) {
        if (!canZoom(step)) return
        val scale = scaleAfter(step)
        val middle = Point2D.Double(width / 2.0, height / 2.0)
        val staying = drawing.indexOf(selected)?.takeIf(::isMiddleInSight) ?: home?.takeIf(::isMiddleInSight)
        if (staying != null) return zoomAbout(staying, scale, isJump = step == Zoom.ACTUAL_SIZE)
        val aboutMiddle = view.scaledTo(scale, middle)
        if (step != Zoom.ACTUAL_SIZE && drawing.items.indices.any { isEnoughSeen(it, aboutMiddle) }) return moveTo(aboutMiddle)
        val nearest = drawing.items.indices.minBy { view.toScreen(drawing.items[it].box).let { box -> hypot(box.centerX - middle.x, box.centerY - middle.y) } }
        zoomAbout(nearest, scale, isJump = step == Zoom.ACTUAL_SIZE)
    }

    /** Zooms so that what is in sight of the item at [index] stays where it is. */
    private fun zoomAbout(index: Int, scale: Double, isJump: Boolean) {
        val box = drawing.items[index].box
        val seen = seenPart(index)
        val at = seen ?: view.toScreen(box)
        val wasWhole = seen == view.toScreen(box)
        moveTo(view.scaledTo(scale, Point2D.Double(at.centerX, at.centerY)))
        // A box near an edge can grow over it. It only moves for that if all of it can be seen, or if the jump is so big that
        // there is no telling where one was.
        val now = view.toScreen(box)
        val fits = now.width <= width && now.height <= height - coveredAtTop
        if (!isEnoughSeen(index)) scrollTo(index) else if (wasWhole && (fits || isJump)) scrollTo(index, margin = 0.0)
    }

    private fun isMiddleInSight(index: Int): Boolean {
        val box = view.toScreen(drawing.items[index].box)
        return box.centerX > 0 && box.centerX < width && box.centerY > coveredAtTop && box.centerY < height
    }

    /** Whether there is enough of the item at [index] in sight to notice, which is all of one that is smaller than that. */
    private fun isEnoughSeen(index: Int, at: MapView = view): Boolean {
        val box = at.toScreen(drawing.items[index].box)
        val seen = seenPart(index, at) ?: return false
        val least = JBUI.scale(GLIMPSE).toDouble()
        return seen.width >= min(least, box.width - ROUNDING) && seen.height >= min(least, box.height - ROUNDING)
    }

    /** The part of the item at [index] that can be seen in [at], below whatever covers the top. Null if none of it can. */
    private fun seenPart(index: Int, at: MapView = view): Bounds? {
        val box = at.toScreen(drawing.items[index].box)
        // That is as high as the map is zoomed in.
        val top = coveredAtTop * at.scale / view.scale
        val (left, upper) = max(box.x, 0.0) to max(box.y, top)
        val (right, lower) = min(box.right, width.toDouble()) to min(box.bottom, height.toDouble())
        if (right <= left || lower <= upper) return null
        // The same box if all of it can be seen, without rounding.
        return if (left == box.x && upper == box.y && right == box.right && lower == box.bottom) box else Bounds(left, upper, right - left, lower - upper)
    }

    // Not a listener, which would only hear of it after the map has been painted in the wrong place.
    override fun setBounds(x: Int, y: Int, width: Int, height: Int) {
        val isResized = width != this.width || height != this.height
        super.setBounds(x, y, width, height)
        if (!isResized) return
        forgetPictures()
        if (isFitted) fit() else moveTo(view)
    }

    fun scrollTo(index: Int) = scrollTo(index, JBUI.scale(MARGIN).toDouble())

    /** Moves as little as it takes to have the item [margin] inside the edges, or to have its start in sight if it is bigger. */
    private fun scrollTo(index: Int, margin: Double) {
        val box = view.toScreen(drawing.items[index].box)
        fun shift(start: Double, end: Double, size: Int, first: Double = margin): Double =
            if (start < first) first - start else if (end > size - margin) max(size - margin - end, first - start) else 0.0
        val (dx, dy) = shift(box.x, box.right, width) to shift(box.y, box.bottom, height, margin + coveredAtTop)
        if (dx != 0.0 || dy != 0.0) moveTo(view.movedBy(dx, dy))
    }

    // The selection

    /** The item at [point], or -1. */
    open fun itemAt(point: Point): Int {
        val (x, y) = view.toMapX(point.x.toDouble()) to view.toMapY(point.y.toDouble())
        return drawing.items.indexOfLast { it.box.contains(x, y) }
    }

    fun select(index: Int?, isScrolling: Boolean = false) {
        val before = selected
        selected = index?.let { drawing.items[it].key }
        if (isScrolling) {
            // Chosen without the mouse, so it doesn't matter what that happens to be on.
            pointedAt = null
            index?.let(::scrollTo)
            repaint()
        }
        if (before == selected) return
        accessibleMap?.selectionChanged()
        repaint()
    }

    enum class Direction(val x: Int, val y: Int) { LEFT(-1, 0), RIGHT(1, 0), UP(0, -1), DOWN(0, 1) }

    /** The nearest item in [direction], and one straight ahead sooner than one to the side. */
    protected open fun selectNext(direction: Direction) {
        val current = drawing.indexOf(selected)
        if (current == null) {
            firstInSight()?.let { select(it, isScrolling = true) }
            return
        }
        val from = drawing.items[current].box
        fun distance(box: Bounds): Double? {
            val ahead: Double
            val aside: Double
            if (direction.x != 0) {
                ahead = (if (direction.x > 0) box.x - from.right else from.x - box.right)
                aside = abs(box.centerY - from.centerY)
            } else {
                ahead = (box.centerY - from.centerY) * direction.y
                aside = max(0.0, max(box.x - from.right, from.x - box.right))
            }
            return if (ahead < 0 || direction.y != 0 && ahead == 0.0) null else ahead + 3 * aside
        }
        val next = drawing.items.indices.filter { it != current }.mapNotNull { index -> distance(drawing.items[index].box)?.let { index to it } }
            .minByOrNull { it.second } ?: return
        select(next.first, isScrolling = true)
    }

    /** Where the arrow keys start if nothing is selected. */
    protected fun firstInSight(): Int? = drawing.items.indices.filter { isInSight(drawing.items[it].box) }.ifEmpty { drawing.items.indices.toList() }
        .minWithOrNull(compareBy({ drawing.items[it].box.x }, { drawing.items[it].box.y }))

    /**
     * Where a menu goes that is asked for with the keyboard. That is about the selected item, and not about what is in the
     * middle, which is where the IDE puts it if this is null.
     */
    override fun getBestPopupPosition(): Point? {
        val index = drawing.indexOf(selected) ?: return null
        pointOn(index)?.let { return it }
        // It is barely in sight, or so small that what is inside it covers it. Moving the map only helps with the first.
        val before = view.toScreen(drawing.items[index].box)
        if (before.x < 0 || before.y < coveredAtTop || before.right > width || before.bottom > height) scrollTo(index)
        // Failing that, any point of it will do, as the press that the IDE makes up doesn't select.
        pointOn(index)?.let { return it }
        val box = view.toScreen(drawing.items[index].box)
        return Point(box.centerX.toInt().coerceIn(0, max(0, width - 1)), box.centerY.toInt().coerceIn(0, max(0, height - 1)))
    }

    private fun pointOn(index: Int): Point? {
        // An item can be partly out of sight, or under others that are inside it.
        val box = view.toScreen(drawing.items[index].box)
        val inside = JBUI.scale(INSIDE).toDouble()
        for (y in listOf(min(box.centerY, box.y + inside), box.centerY, box.bottom - inside)) for (x in listOf(min(box.centerX, box.x + 2 * inside), box.centerX, box.right - inside)) {
            val point = Point(x.toInt(), y.toInt())
            if (contains(point) && itemAt(point) == index) return point
        }
        return null
    }

    private inner class Mouse : MouseAdapter() {
        private var pressedAt: Point? = null
        private var viewAtPress = view
        private var isDragging = false

        /** What the first of several quick clicks was on. It can open something that moves everything else. */
        private var firstClicked: String? = null

        override fun mousePressed(e: MouseEvent) {
            requestFocusInWindow()
            val isMenu = e.isPopupTrigger || SwingUtilities.isRightMouseButton(e)
            pressedAt = if (isMenu || !SwingUtilities.isLeftMouseButton(e)) null else e.point
            viewAtPress = view
            isDragging = false
            // The menu is about the item it opens on. But for one asked for with the keyboard, the IDE makes up a press with no
            // button held down, and that menu is about what is selected, whatever is at that place.
            if (isMenu && e.modifiersEx != 0) select(itemAt(e.point).takeIf { it >= 0 })
        }

        override fun mouseDragged(e: MouseEvent) {
            val start = pressedAt ?: return
            // A hand is never quite still during a click.
            if (!isDragging && start.distance(e.point) < JBUI.scale(DRAG_DISTANCE)) return
            isDragging = true
            cursor = Cursor.getPredefinedCursor(Cursor.MOVE_CURSOR)
            moveTo(viewAtPress.movedBy((e.x - start.x).toDouble(), (e.y - start.y).toDouble()))
        }

        // Not mouseClicked, which never comes if the pointer moved at all.
        override fun mouseReleased(e: MouseEvent) {
            val wasPressed = pressedAt != null
            pressedAt = null
            if (wasPressed && !isDragging) {
                val index = itemAt(e.point)
                val key = drawing.items.getOrNull(index)?.key
                if (e.clickCount <= 1) firstClicked = key
                if (key == firstClicked) {
                    select(index.takeIf { it >= 0 })
                    if (index >= 0) open(drawing.items[index], e.clickCount > 1)
                }
            }
            isDragging = false
            pointAt(e.point)
        }

        override fun mouseMoved(e: MouseEvent) = pointAt(e.point)

        override fun mouseExited(e: MouseEvent) = pointAt(null)

        private fun pointAt(point: Point?) {
            val index = point?.let(::itemAt)?.takeIf { it >= 0 }
            cursor = Cursor.getPredefinedCursor(if (index != null && actionFor(drawing.items[index]) != null) Cursor.HAND_CURSOR else Cursor.DEFAULT_CURSOR)
            if (index == pointedAt) return
            pointedAt = index
            repaint()
        }

        override fun mouseWheelMoved(e: MouseWheelEvent) {
            val isZoom = if (SystemInfoRt.isMac) e.isMetaDown else e.isControlDown
            if (isZoom) {
                zoom(ZOOM_STEP.pow(-e.preciseWheelRotation), e.point)
            } else {
                val distance = -e.preciseWheelRotation * e.scrollAmount * JBUI.scale(SCROLL_STEP)
                // With Shift it is sideways. That is also how macOS reports a sideways swipe.
                moveTo(if (e.modifiersEx and InputEvent.SHIFT_DOWN_MASK != 0) view.movedBy(distance, 0.0) else view.movedBy(0.0, distance))
            }
            pointAt(e.point)
        }
    }

    override fun getToolTipText(event: MouseEvent): String? {
        return toolTipFor(drawing.items[itemAt(event.point).takeIf { it >= 0 } ?: return null])
    }

    // Painting

    override fun paintComponent(g: Graphics) {
        g.color = MapColors.background
        g.fillRect(0, 0, width, height)
        status.paint(this, g)
        if (drawing.items.isEmpty()) return
        val selectedIndex = drawing.indexOf(selected)
        val focused = pointedAt ?: selectedIndex
        val clip = g.clipBounds ?: Rectangle(size)
        val key = PictureKey(drawing, view, size, focused != null, listOf(MapColors.background.rgb, MapColors.text.rgb))
        val picture = pictures.firstOrNull { it.key == key }
        if (picture != null) UIUtil.drawImage(g, picture.image, 0, 0, null) else {
            val isRough = onCopyOf(g) { paintAll(it, clip, drawing, view, key.isFaded, isQuick = true) }
            if (isRough && !isMoving) paintPicture(key, g)
        }
        if (focused != null) onCopyOf(g) { paintFocus(it, clip, focused, selectedIndex) }
    }

    /** The painting leaves its scale behind. */
    private inline fun <T> onCopyOf(g: Graphics, paint: (Graphics2D) -> T): T {
        val own = g.create() as Graphics2D
        return try {
            paint(own)
        } finally {
            own.dispose()
        }
    }

    private data class PictureKey<D>(val drawing: D, val view: MapView, val size: Dimension, val isFaded: Boolean, val colors: List<Int>)

    private class Picture<D>(val key: PictureKey<D>, val image: BufferedImage)

    /**
     * The whole canvas with every line smooth. Only for when there are so many of them that it takes too long to do while
     * someone waits. Pointing at another item changes nothing about it, so there are two at most, a faded one and one that isn't.
     */
    private var pictures: List<Picture<D>> = emptyList()
    private var beingPainted: PictureKey<D>? = null

    /** They hold on to their drawing too, and a small map never replaces them. */
    private fun forgetPictures() {
        pictures = emptyList()
        beingPainted = null
    }

    private fun paintPicture(key: PictureKey<D>, g: Graphics) {
        if (beingPainted == key) return
        beingPainted = key
        val image = ImageUtil.createImage(g, key.size.width, key.size.height, BufferedImage.TYPE_INT_RGB)
        AppExecutorUtil.getAppExecutorService().execute {
            val own = image.createGraphics()
            own.color = MapColors.background
            own.fillRect(0, 0, key.size.width, key.size.height)
            paintAll(own, Rectangle(key.size), key.drawing, key.view, key.isFaded, isQuick = false)
            own.dispose()
            SwingUtilities.invokeLater {
                // Something else may have been asked for since.
                if (beingPainted == key) {
                    beingPainted = null
                    pictures = pictures.filter { it.key == key.copy(isFaded = !key.isFaded) } + Picture(key, image)
                    repaint()
                }
            }
        }
    }

    // Accessibility

    private var accessibleMap: AccessibleMap? = null

    private fun itemFor(drawing: D, index: Int): AccessibleItem {
        val item = drawing.items[index]
        return AccessibleItem(this, item, index, describe(index), actionFor(item), { fillOf(item) }) { open(item, goThere = true) }
    }

    override fun getAccessibleContext(): AccessibleContext =
        accessibleMap ?: AccessibleMap().also { accessibleMap = it; accessibleContext = it }

    /** A list with an entry for each item, as they are only painted. */
    private inner class AccessibleMap : AccessibleJComponent(), AccessibleSelection {
        private var entries: List<AccessibleItem> = entriesOf(drawing)

        init {
            accessibleName = title
        }

        private fun entriesOf(drawing: D) = drawing.items.indices.map { itemFor(drawing, it) }

        fun itemsChanged() {
            entries = entriesOf(drawing)
            firePropertyChange(ACCESSIBLE_INVALIDATE_CHILDREN, null, this)
        }

        fun selectionChanged() {
            firePropertyChange(ACCESSIBLE_SELECTION_PROPERTY, null, null)
            firePropertyChange(ACCESSIBLE_ACTIVE_DESCENDANT_PROPERTY, null, getAccessibleSelection(0))
        }

        override fun getAccessibleRole(): AccessibleRole = AccessibleRole.LIST
        override fun getAccessibleChildrenCount(): Int = entries.size
        override fun getAccessibleChild(i: Int): Accessible? = entries.getOrNull(i)
        override fun getAccessibleAt(p: Point): Accessible? = entries.getOrNull(itemAt(p))
        override fun getAccessibleSelection(): AccessibleSelection = this
        override fun getAccessibleSelectionCount(): Int = if (drawing.indexOf(selected) == null) 0 else 1
        override fun getAccessibleSelection(i: Int): Accessible? = drawing.indexOf(selected)?.takeIf { i == 0 }?.let(entries::get)
        override fun isAccessibleChildSelected(i: Int): Boolean = i == drawing.indexOf(selected)
        override fun addAccessibleSelection(i: Int) = select(i.takeIf { it in entries.indices }, isScrolling = true)
        override fun removeAccessibleSelection(i: Int) = clearAccessibleSelection()
        override fun clearAccessibleSelection() = select(null)
        override fun selectAllAccessibleSelection() = Unit
    }

    companion object {
        private const val MARGIN = 24
        private const val INSIDE = 6
        private const val GLIMPSE = 6
        private const val DRAG_DISTANCE = 4
        private const val SCROLL_STEP = 16
        private const val ZOOM_STEP = 1.1
        private const val REST_MILLIS = 150
        private const val ROUNDING = 1e-9

        /** Two clicks of a button double the size. */
        private val BUTTON_STEP = sqrt(2.0)
    }
}
