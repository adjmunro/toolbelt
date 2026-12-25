package nz.adjmunro.toolbelt.palette

import com.intellij.openapi.Disposable
import com.intellij.openapi.ui.Splitter
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.impl.ToolWindowManagerImpl
import com.intellij.toolWindow.ToolWindowPane
import com.intellij.ui.JBColor
import com.intellij.ui.OnePixelSplitter
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.components.JBPanelWithEmptyText
import java.awt.BorderLayout
import java.awt.Point
import java.awt.Rectangle
import javax.swing.JComponent
import javax.swing.JFrame
import javax.swing.JPanel
import javax.swing.SwingUtilities

/** What fills a palette's window: the tabs, and below them the tool windows of the front one. */
internal class PaletteView(private val frame: JFrame, private val manager: ToolWindowManagerImpl, actions: TabStrip.Actions, private val owner: Owner) :
    JPanel(BorderLayout()), Disposable {
    interface Owner {
        fun shareChanged(tab: Int, path: List<Int>, share: Float)
        fun bringHere(tab: Int, toolWindow: String)
        fun title(toolWindow: String): String
    }

    val strip = TabStrip(actions)
    private val content = Stack()
    private val hint = Hint()
    private val tabs = LinkedHashMap<Int, TabView>()

    /** Null while the front tab has nothing to show. */
    var front: TabView? = null
        private set

    init {
        background = JBColor.namedColor("MainWindow.background", JBColor.PanelBackground)
        content.add(hint)
        add(strip, BorderLayout.NORTH)
        add(content, BorderLayout.CENTER)
    }

    val contentBounds: Rectangle get() = content.boundsOnScreen()

    /** The tool windows that will lose their cell in the next [update], whether they get a new one or not. */
    fun losing(palette: Palette?): Set<String> = outdated(palette).flatMapTo(mutableSetOf()) { it.cells.keys }

    private fun outdated(palette: Palette?) = tabs.values.filter { view -> palette?.tabs?.firstOrNull { it.id == view.tab }?.root?.shape() != view.shape }

    /** Before any palette makes new cells. One that replaces an old one has the same pane ID, and the IDE removes panes by ID. */
    fun removeOutdated(palette: Palette?) {
        for (view in outdated(palette)) {
            tabs.remove(view.tab)
            if (front === view) front = null
            content.remove(view)
            Disposer.dispose(view)
        }
    }

    fun update(palette: Palette, cellOf: (String) -> Int?) {
        for (tab in palette.tabs) {
            val root = tab.root ?: continue
            val view = tabs.getOrPut(tab.id) {
                TabView(tab.id, root).also {
                    Disposer.register(this, it)
                    content.add(it)
                }
            }
            view.update(root) { cellOf(it) == tab.id }
        }
        val shown = palette.front
        front = shown?.let { tabs[it.id] }?.takeIf { view -> view.cells.values.any { it.isVisible } }
        // The others stay in the window, hidden. Taking a pane out of its window breaks it for good.
        for (view in tabs.values) view.isVisible = view === front
        hint.isVisible = front == null
        hint.explain(hasHidden = shown?.root != null)
        updateStrip(palette)
        revalidate()
        repaint()
        frame.validate()
    }

    fun updateStrip(palette: Palette) = strip.update(palette.tabs.map { it.id to it.label() }, palette.selected)

    fun focusHint() {
        hint.requestFocusInWindow()
    }

    private fun PaletteTab.label(): String = name.ifEmpty {
        val shown = root.cells.filter { it.visible }.ifEmpty { root.cells }
        if (shown.isEmpty()) "New Tab" else shown.joinToString(", ") { owner.title(it.id) }
    }

    override fun dispose() {
        tabs.clear()
    }

    private class Hint : JBPanelWithEmptyText(BorderLayout()) {
        init {
            isFocusable = true
        }

        fun explain(hasHidden: Boolean) {
            emptyText.text = if (hasHidden) "The tool windows in this tab are hidden" else "This tab is empty"
            if (hasHidden) emptyText.appendLine("Open one with its shortcut or from View | Tool Windows")
            emptyText.appendLine("Drag a tool window here by its button or header,")
            emptyText.appendLine("or right-click its header and choose Move to Palette")
        }
    }

    /** One tab. It keeps its panes while it is hidden, and lives until the arrangement of its cells changes. */
    inner class TabView(val tab: Int, root: Node) : JPanel(BorderLayout()), Disposable {
        val shape = root.shape()
        val cells = LinkedHashMap<String, Cell>()
        private val splitters = LinkedHashMap<List<Int>, Splitter>()
        private var updating = false

        init {
            isOpaque = false
            add(build(root, emptyList()), BorderLayout.CENTER)
        }

        private fun build(node: Node, path: List<Int>): JComponent {
            if (node.isCell) return Cell(tab, node.id).also {
                cells[node.id] = it
                Disposer.register(this, it)
            }
            val splitter = OnePixelSplitter(node.down, node.share, 0.05f, 0.95f)
            splitter.isOpaque = false
            splitter.firstComponent = build(node.parts[0], path + 0)
            splitter.secondComponent = build(node.parts[1], path + 1)
            splitter.addPropertyChangeListener(Splitter.PROP_PROPORTION) {
                if (!updating) owner.shareChanged(tab, path, splitter.proportion)
            }
            splitters[path] = splitter
            return splitter
        }

        fun update(root: Node, isHere: (String) -> Boolean) {
            for (node in root.cells) {
                val cell = cells.getValue(node.id)
                cell.isVisible = node.visible && manager.getToolWindow(node.id)?.isAvailable == true
                cell.isHere = isHere(node.id)
            }
            updating = true
            for ((path, splitter) in splitters) {
                splitter.proportion = path.fold(root) { node, part -> node.parts[part] }.share
            }
            updating = false
        }

        override fun dispose() = Unit
    }

    /** One tool window. The IDE sees a tool window pane like the one in its main window, with a single place taken. */
    inner class Cell(tab: Int, val id: String) : Stack(), Disposable {
        private val pane = ToolWindowPane.create(frame, paneOf(tab, id))
        private val elsewhere = JBPanelWithEmptyText(BorderLayout())

        /** False while another palette shows this tool window. */
        var isHere = true
            set(value) {
                field = value
                pane.isVisible = value
                elsewhere.isVisible = !value
            }

        init {
            add(pane)
            add(elsewhere)
            elsewhere.isVisible = false
            PlatformInternals.addPane(manager, pane, this)
            elsewhere.emptyText.text = "${owner.title(id)} is in another palette"
            elsewhere.emptyText.appendLine("Bring here", SimpleTextAttributes.LINK_ATTRIBUTES) { owner.bringHere(tab, id) }
        }

        /** The IDE remembers where the focus was last. That must not lead to us once the plugin is gone. */
        override fun dispose() = removeAll()
    }
}

/** All in the same place. Only one is visible at a time. */
internal open class Stack : JPanel(null) {
    init {
        isOpaque = false
    }

    override fun doLayout() {
        for (child in components) child.setBounds(0, 0, width, height)
    }
}

internal fun JComponent.boundsOnScreen(): Rectangle = Rectangle(size).also { bounds ->
    val corner = Point()
    SwingUtilities.convertPointToScreen(corner, this)
    bounds.location = corner
}
