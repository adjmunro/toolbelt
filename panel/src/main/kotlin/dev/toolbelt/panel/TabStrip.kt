package dev.toolbelt.panel

import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.ui.Messages
import com.intellij.ui.InplaceButton
import com.intellij.ui.JBColor
import com.intellij.ui.PopupHandler
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.WrapLayout
import java.awt.BorderLayout
import java.awt.Component
import java.awt.FlowLayout
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.accessibility.AccessibleContext
import javax.accessibility.AccessibleRole
import javax.swing.JPanel
import javax.swing.SwingUtilities

/** The tabs along the top of the panel. Drag one to move it, double-click it to rename it, middle-click it to close it. */
internal class TabStrip(private val panel: ControlPanel) : JPanel(WrapLayout(FlowLayout.LEADING, JBUI.scale(4), JBUI.scale(4))) {
    private val add = InplaceButton("New Tab", AllIcons.General.Add) { panel.addTab() }
    private var shown: Pair<List<String>, Int>? = null

    /** The tab under the mouse button. Tabs are made again when they change, so this is an index and not the tab. */
    private var dragged: Int? = null

    val tabs: List<Tab> get() = components.filterIsInstance<Tab>()

    init {
        background = JBColor.namedColor("MainWindow.background", JBColor.PanelBackground)
        add.accessibleContext.accessibleName = "New Tab"
        add.border = JBUI.Borders.empty(4)
    }

    fun update(state: PanelState) {
        val now = state.tabs.map { it.name } to state.selected
        if (now == shown) return
        shown = now
        if (tabs.map { it.name } == now.first) {
            // Swing sends the rest of a drag to the component it began on, so keep it if that will do.
            tabs.forEach { it.isSelected = it.index == state.selected }
        } else {
            removeAll()
            now.first.forEachIndexed { index, name -> add(Tab(index, name, index == state.selected)) }
            add(add)
        }
        revalidate()
        repaint()
    }

    fun rename(index: Int) {
        val old = tabs.getOrNull(index)?.name ?: return
        val name = Messages.showInputDialog(this, "Name:", "Rename Tab", null, old, null) ?: return
        panel.rename(index, name)
    }

    private fun drag(event: MouseEvent) {
        val from = dragged ?: return
        val point = SwingUtilities.convertPoint(event.component, event.point, this)
        // Past the middle of another tab. Any sooner and tabs of unequal width would swap back and forth.
        val to = tabs.firstOrNull { tab ->
            tab.index != from && point.y in tab.y until tab.y + tab.height &&
                if (tab.index > from) point.x in tab.x + tab.width / 2 until tab.x + tab.width else point.x in tab.x until tab.x + tab.width / 2
        } ?: return
        dragged = to.index
        panel.moveTab(from, to.index)
    }

    inner class Tab(val index: Int, name: String, selected: Boolean) : JPanel(BorderLayout(JBUI.scale(4), 0)) {
        var isSelected: Boolean = selected
            set(value) {
                field = value
                repaint()
            }

        private var hovered = false
        private val close = InplaceButton("Close Tab", AllIcons.Actions.Close) { panel.closeTab(index) }.apply {
            setIcons(AllIcons.Actions.Close, AllIcons.Actions.CloseHovered, AllIcons.Actions.CloseHovered)
        }

        init {
            this.name = name
            isOpaque = false
            border = JBUI.Borders.empty(3, 10, 3, 6)
            add(JBLabel(name), BorderLayout.CENTER)
            add(close, BorderLayout.EAST)
            addMouseListener(Mouse())
            addMouseMotionListener(object : MouseAdapter() {
                override fun mouseDragged(e: MouseEvent) = drag(e)
            })
            addMouseListener(object : PopupHandler() {
                override fun invokePopup(component: Component, x: Int, y: Int) {
                    // The actions are about the selected tab.
                    panel.select(index)
                    val group = ActionManager.getInstance().getAction("Toolbelt.ControlPanel.Tabs") as? ActionGroup ?: return
                    ActionManager.getInstance().createActionPopupMenu(ActionPlaces.POPUP, group).component.show(component, x, y)
                }
            })
        }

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
                if (e.button != MouseEvent.BUTTON1 || e.isPopupTrigger) return
                dragged = index
                panel.select(index)
            }

            override fun mouseReleased(e: MouseEvent) {
                dragged = null
            }

            override fun mouseClicked(e: MouseEvent) {
                when {
                    e.button == MouseEvent.BUTTON2 -> panel.closeTab(index)
                    e.button == MouseEvent.BUTTON1 && e.clickCount == 2 -> rename(index)
                }
            }
        }
    }
}
