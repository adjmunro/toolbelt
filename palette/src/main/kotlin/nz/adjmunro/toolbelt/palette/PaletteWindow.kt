package nz.adjmunro.toolbelt.palette

import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.FrameWrapper
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.SystemInfo
import com.intellij.openapi.wm.WindowManager
import com.intellij.ui.ScreenUtil
import com.intellij.util.ui.JBUI
import com.jetbrains.JBR
import java.awt.Rectangle
import javax.swing.JComponent
import javax.swing.JFrame

/** A palette's window. Tests can't show any, so they bring their own. */
internal interface PaletteWindow {
    val frame: JFrame

    /** [content] is made for [frame], so it can only be given once that exists. */
    fun show(content: JComponent, strip: TabStrip, bounds: Rectangle?, focus: Boolean)

    /** Calls the `onClosing` of whoever made it. */
    fun close()

    fun interface Factory {
        /** [onClosing] runs first, whoever closes the window, while everything in it still works. */
        fun create(project: Project, onClosing: () -> Unit): PaletteWindow
    }
}

/** A window of the kind the IDE uses for a tool window in "Window" mode, so shortcuts, Find Action and the menu bar work. */
internal class FramePaletteWindow private constructor(private val project: Project, private val onClosing: () -> Unit) : PaletteWindow {
    private val wrapper = FrameWrapper(project, title = "Palette: ${project.name}")
    private var closing = false
    override val frame: JFrame = wrapper.getFrame() as JFrame

    init {
        wrapper.setOnCloseHandler {
            closing()
            true
        }
        // The IDE can also dispose of the window without asking.
        Disposer.register(wrapper) {
            closing()
            // Java may hold on to a window that had the focus.
            wrapper.setOnCloseHandler(null)
        }
    }

    private fun closing() {
        if (closing) return
        closing = true
        onClosing()
    }

    override fun show(content: JComponent, strip: TabStrip, bounds: Rectangle?, focus: Boolean) {
        wrapper.component = content
        val ownTitleBar = putInTitleBar(strip)
        // The screen it was on may be gone.
        if (bounds != null && ScreenUtil.isVisible(bounds)) {
            frame.bounds = bounds
        } else {
            frame.size = JBUI.size(DEFAULT_WIDTH, DEFAULT_HEIGHT)
            frame.setLocationRelativeTo(WindowManager.getInstance().getFrame(project))
        }
        frame.isAutoRequestFocus = focus
        try {
            wrapper.show(false)
        } finally {
            frame.isAutoRequestFocus = true
        }
        // The IDE leaves room for a title bar of its own.
        if (ownTitleBar) frame.rootPane.border = JBUI.Borders.empty()
        frame.validate()
    }

    /**
     * Puts the tabs next to the window's own buttons, as the main toolbar has it. Dragging the strip then sends ordinary
     * mouse events, so the window can be moved and snapped by [Dragging]. Without the JetBrains Runtime the window gets a
     * title bar above the tabs instead, and [Dragging] has to watch it from the outside.
     */
    private fun putInTitleBar(strip: TabStrip): Boolean {
        if (!SystemInfo.isMac) return false
        val decorations = JBR.getWindowDecorations() ?: return false
        val bar = decorations.createCustomTitleBar()
        bar.height = strip.preferredSize.height.toFloat()
        decorations.setCustomTitleBar(frame, bar)
        frame.rootPane.putClientProperty("apple.awt.windowTitleVisible", false)
        strip.leading = maxOf(bar.leftInset.toInt(), WINDOW_BUTTONS)
        return true
    }

    override fun close() {
        closing = true
        wrapper.close()
    }

    companion object : PaletteWindow.Factory {
        private const val DEFAULT_WIDTH = 720
        private const val DEFAULT_HEIGHT = 520

        /** The width of macOS's three buttons and the space around them. They don't scale with the IDE. */
        private const val WINDOW_BUTTONS = 78

        override fun create(project: Project, onClosing: () -> Unit): PaletteWindow = FramePaletteWindow(project, onClosing)
    }
}
