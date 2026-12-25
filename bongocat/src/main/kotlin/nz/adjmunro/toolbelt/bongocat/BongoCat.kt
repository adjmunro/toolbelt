package nz.adjmunro.toolbelt.bongocat

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.event.VisibleAreaEvent
import com.intellij.openapi.editor.event.VisibleAreaListener
import com.intellij.ui.scale.JBUIScale
import java.awt.AlphaComposite
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Point
import java.awt.Rectangle
import javax.swing.JComponent
import javax.swing.Timer
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * One cat in one editor, from the first key until it goes away. It is a child of the text component, only
 * as big as the picture, so showing it repaints a small patch and not the whole editor.
 */
internal class BongoCat(private val editor: Editor, private val owner: BongoCats) : JComponent(), Disposable {
    private val drumming = Drumming()

    /** Top left of the caret, from the corner of the visible area. The cat keeps its place when the text scrolls. */
    private var caret = Point()

    /** Where the caret went during the BAM effect, which stays put until it ends. */
    private var nextCaret = Point()

    // One shot, set again after each change, so it stops by itself once nothing is left to change.
    private val timer = Timer(0) { owner.guarded { catchUp() } }.apply { isRepeats = false }

    private val scrollListener = object : VisibleAreaListener {
        override fun visibleAreaChanged(e: VisibleAreaEvent) = owner.guarded { place() }
    }

    val frame: Frame? get() = drumming.frame

    val isTimerRunning: Boolean get() = timer.isRunning

    init {
        isOpaque = false
        isFocusable = false
        editor.contentComponent.add(this)
        editor.scrollingModel.addVisibleAreaListener(scrollListener)
    }

    /** The mouse goes straight through to the text. */
    override fun contains(x: Int, y: Int): Boolean = false

    fun keyTyped() {
        val now = owner.now()
        drumming.advance(now, BongoCatSettings.getInstance().state.bam)
        drumming.keyTyped(now)
        // The primary caret. With several, the others type along without a cat.
        val primary = editor.visualPositionToXY(editor.caretModel.primaryCaret.visualPosition)
        // Where the text will be once the scroll to the caret has finished, if one has just begun.
        val view = editor.scrollingModel.visibleAreaOnScrollingFinished
        nextCaret = Point(primary.x - view.x, primary.y - view.y)
        show(now)
    }

    fun catchUp() {
        val now = owner.now()
        drumming.advance(now, BongoCatSettings.getInstance().state.bam)
        show(now)
    }

    private fun show(now: Long) {
        val wait = drumming.untilNextChange(now)
        if (wait == null) {
            owner.remove(editor)
            return
        }
        if (!drumming.isBam) caret = nextCaret
        place()
        repaint()
        timer.initialDelay = wait.toInt()
        timer.restart()
    }

    private fun place() {
        val view = editor.scrollingModel.visibleArea
        val width = pictureWidth()
        val height = pictureHeight(width)
        val gap = JBUIScale.scale(CARET_GAP)
        val x = (caret.x - width / 2).coerceIn(0, (view.width - width).coerceAtLeast(0))
        val above = caret.y - height - gap
        val y = if (above >= 0) above else caret.y + editor.lineHeight + gap
        val bounds = Rectangle(view.x + x, view.y + y, width, height)
        if (drumming.isBam) {
            bounds.grow(roomToGrow(width), roomToGrow(height))
        }
        setBounds(bounds)
    }

    override fun paintComponent(g: Graphics) {
        try {
            paintCat(g)
        } catch (e: Throwable) {
            // The editor is in the middle of painting itself, so take the cat out of it afterwards.
            ApplicationManager.getApplication().invokeLater { owner.guarded { throw e } }
        }
    }

    private fun paintCat(g: Graphics) {
        val frame = drumming.frame ?: return
        val art = owner.art ?: return
        val now = owner.now()
        val progress = drumming.bamProgress(now)
        val scale = 1 + (BAM_MAX_SCALE - 1) * progress
        val pictureWidth = pictureWidth()
        val pictureHeight = pictureHeight(pictureWidth)
        var x = (width - pictureWidth * scale) / 2.0
        var y = (height - pictureHeight * scale) / 2.0
        if (drumming.isShaking(now)) {
            x += Random.nextInt(-BAM_SHAKE, BAM_SHAKE + 1)
            y += Random.nextInt(-BAM_SHAKE, BAM_SHAKE + 1)
        }
        val g2 = g.create() as Graphics2D
        try {
            val opacity = BongoCatSettings.getInstance().opacity / 100f
            g2.composite = AlphaComposite.SrcOver.derive(opacity * (1 - progress))
            art.draw(g2, frame, x, y, pictureWidth, pictureHeight, scale, if (drumming.isBam) BAM_MAX_SCALE else 1f)
        } finally {
            g2.dispose()
        }
    }

    private fun pictureWidth() = JBUIScale.scale(WIDTH * BongoCatSettings.getInstance().size / 100)

    private fun pictureHeight(width: Int) = (width * ASPECT).roundToInt()

    private fun roomToGrow(side: Int) = ceil(side * (BAM_MAX_SCALE - 1) / 2).toInt() + BAM_SHAKE

    override fun dispose() {
        timer.stop()
        editor.scrollingModel.removeVisibleAreaListener(scrollListener)
        val parent = parent ?: return
        val patch = bounds
        parent.remove(this)
        parent.repaint(patch.x, patch.y, patch.width, patch.height)
    }

    companion object {
        private const val WIDTH = 100
        private const val ASPECT = 289 / 457f
        private const val CARET_GAP = 10
        private const val BAM_SHAKE = 5
        private const val BAM_MAX_SCALE = 2f
    }
}
