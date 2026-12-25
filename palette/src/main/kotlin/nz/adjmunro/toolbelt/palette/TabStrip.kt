package nz.adjmunro.toolbelt.palette

import com.intellij.icons.AllIcons
import com.intellij.ui.InplaceButton
import com.intellij.ui.JBColor
import com.intellij.ui.PopupHandler
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Point
import java.awt.RenderingHints
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.accessibility.AccessibleContext
import javax.accessibility.AccessibleRole
import javax.accessibility.AccessibleState
import javax.accessibility.AccessibleStateSet
import javax.swing.JPanel

/** The tabs along the top of a palette. [Dragging] moves them, and the window with them. */
internal class TabStrip(private val actions: Actions) : JPanel(null) {
    interface Actions {
        fun select(tab: Int)
        fun close(tab: Int)
        fun rename(tab: Int)
        fun add()
        fun showMenu(tab: Int, component: Component, x: Int, y: Int)
        fun zoom()
    }

    private val add = InplaceButton("New Tab", AllIcons.General.Add) { actions.add() }
    private var shown: List<Pair<Int, String>> = emptyList()
    var tabs: List<Tab> = emptyList()
        private set

    /** Room for the window's own buttons, if the strip sits next to them. */
    var leading: Int = 0
        set(value) {
            field = value
            revalidate()
        }

    init {
        background = JBColor.namedColor("MainWindow.background", JBColor.PanelBackground)
        add.accessibleContext.accessibleName = "New Tab"
        add(add)
        // Having a listener also tells the JetBrains Runtime that the mouse is ours here, and not the title bar's.
        addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                if (e.button == MouseEvent.BUTTON1 && e.clickCount == 2) actions.zoom()
            }
        })
    }

    fun update(tabs: List<Pair<Int, String>>, selected: Int) {
        if (tabs != shown) {
            shown = tabs
            this.tabs.forEach(::remove)
            this.tabs = tabs.map { (id, name) -> Tab(id, name).also(::add) }
            revalidate()
        }
        this.tabs.forEachIndexed { index, tab -> tab.isSelected = index == selected }
        repaint()
    }

    fun tabAt(point: Point): Tab? = tabs.firstOrNull { it.bounds.contains(point) }

    /** On something that does its own thing when clicked. */
    fun isOnButton(point: Point): Boolean = add.bounds.contains(point) || tabAt(point)?.let { it.isOnClose(Point(point.x - it.x, point.y - it.y)) } == true

    override fun getPreferredSize(): Dimension = Dimension(0, JBUI.scale(HEIGHT))

    /** Tabs shrink when there are too many of them, so that all can be reached. */
    override fun doLayout() {
        val gap = JBUI.scale(4)
        val plus = JBUI.scale(24)
        val room = width - leading - gap * (tabs.size + 2) - plus
        val wanted = tabs.sumOf { it.preferredSize.width }
        val height = height - 2 * gap
        var x = leading + gap
        for (tab in tabs) {
            val width = if (wanted <= room) tab.preferredSize.width else maxOf(tab.preferredSize.width * room / wanted, JBUI.scale(24))
            tab.setBounds(x, gap, width, height)
            x += width + gap
        }
        add.setBounds(x, gap, plus, height)
    }

    override fun paintComponent(g: Graphics) {
        g.color = background
        g.fillRect(0, 0, width, height)
    }

    inner class Tab(val id: Int, name: String) : JPanel(BorderLayout(JBUI.scale(4), 0)) {
        var isSelected: Boolean = false
        private var hovered = false
        private val close = InplaceButton("Close Tab", AllIcons.Actions.Close) { actions.close(id) }.apply {
            setIcons(AllIcons.Actions.Close, AllIcons.Actions.CloseHovered, AllIcons.Actions.CloseHovered)
        }

        init {
            this.name = name
            isOpaque = false
            border = JBUI.Borders.empty(0, 10, 0, 6)
            add(JBLabel(name), BorderLayout.CENTER)
            add(close, BorderLayout.EAST)
            addMouseListener(Mouse())
            addMouseListener(object : PopupHandler() {
                override fun invokePopup(component: Component, x: Int, y: Int) = actions.showMenu(id, component, x, y)
            })
        }

        fun isOnClose(point: Point): Boolean = close.bounds.contains(point)

        override fun getPreferredSize(): Dimension = super.getPreferredSize().apply { width = minOf(width, JBUI.scale(MAX_WIDTH)) }

        override fun paintComponent(g: Graphics) {
            val colour = when {
                isSelected -> JBUI.CurrentTheme.ActionButton.pressedBackground()
                hovered -> JBUI.CurrentTheme.ActionButton.hoverBackground()
                else -> return
            }
            val g2 = g.create() as Graphics2D
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.color = colour
            g2.fillRoundRect(0, 0, width, height, JBUI.scale(8), JBUI.scale(8))
            g2.dispose()
        }

        override fun getAccessibleContext(): AccessibleContext {
            if (accessibleContext == null) {
                accessibleContext = object : AccessibleJPanel() {
                    override fun getAccessibleRole(): AccessibleRole = AccessibleRole.PAGE_TAB
                    override fun getAccessibleName(): String = this@Tab.name
                    override fun getAccessibleStateSet(): AccessibleStateSet = super.getAccessibleStateSet().apply { if (isSelected) add(AccessibleState.SELECTED) }
                }
            }
            return accessibleContext
        }

        private inner class Mouse : MouseAdapter() {
            override fun mouseEntered(e: MouseEvent) = hover(true)
            override fun mouseExited(e: MouseEvent) = hover(false)

            private fun hover(on: Boolean) {
                hovered = on
                repaint()
            }

            override fun mousePressed(e: MouseEvent) {
                if (e.button == MouseEvent.BUTTON1 && !e.isPopupTrigger) actions.select(id)
            }

            override fun mouseClicked(e: MouseEvent) {
                when {
                    e.button == MouseEvent.BUTTON2 -> actions.close(id)
                    e.button == MouseEvent.BUTTON1 && e.clickCount == 2 -> actions.rename(id)
                }
            }
        }
    }

    private companion object {
        const val HEIGHT = 36
        const val MAX_WIDTH = 220
    }
}
