package nz.adjmunro.toolbelt.gradlefiles

import com.intellij.openapi.project.Project
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vcs.FileStatusManager
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.ui.ColoredListCellRenderer
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBPanel
import com.intellij.ui.speedSearch.SpeedSearchUtil
import com.intellij.util.IconUtil
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Graphics
import java.awt.Point
import java.awt.event.MouseEvent
import javax.swing.AbstractListModel
import javax.swing.JList
import javax.swing.ListCellRenderer
import javax.swing.ToolTipManager

internal class GradleRow(
    val file: GradleFile,
    val build: BuildFiles,
    /** Whether the name of the build goes above this row. */
    val heading: Boolean,
)

internal class GradleRows : AbstractListModel<GradleRow>() {
    var rows: List<GradleRow> = emptyList()
        private set

    fun set(builds: List<BuildFiles>) {
        // With only one build there is nothing to tell apart.
        rows = builds.flatMap { build -> build.files.mapIndexed { index, file -> GradleRow(file, build, index == 0 && builds.size > 1) } }
        fireContentsChanged(this, 0, maxOf(rows.size - 1, 0))
    }

    override fun getSize(): Int = rows.size
    override fun getElementAt(index: Int): GradleRow = rows[index]
}

/** The rows of every build, with the name of the build above its first one. */
internal open class GradleFilesList(private val project: Project, private val rows: GradleRows) : JBList<GradleRow>(rows) {
    private val renderer = Renderer(project)

    init {
        cellRenderer = renderer
        ToolTipManager.sharedInstance().registerComponent(this)
    }

    /** Never wider than the tool window. A row that doesn't fit is shortened, and shown in full under the pointer. */
    override fun getScrollableTracksViewportWidth(): Boolean = true

    /** The row at [point], or -1 on the name of a build and below the last row. */
    fun rowAt(point: Point): Int {
        val index = locationToIndex(point)
        val bounds = if (index < 0) null else getCellBounds(index, index)
        if (bounds == null || !bounds.contains(point)) return -1
        return if (rows.rows[index].heading && point.y < bounds.y + renderer.headingHeight(this, index)) -1 else index
    }

    override fun processMouseEvent(e: MouseEvent) {
        val isPress = e.id == MouseEvent.MOUSE_PRESSED
        // Not a release, as that can be the end of a press on a row.
        if (isPress || e.id == MouseEvent.MOUSE_CLICKED) {
            val row = rowAt(e.point)
            // Swing would take these for a click on the nearest row.
            if (row < 0) {
                if (isPress) requestFocusInWindow()
                return
            }
            // The menu is about the row it opens on.
            if (isPress && (e.isPopupTrigger || e.button == MouseEvent.BUTTON3) && !isSelectedIndex(row)) selectedIndex = row
        }
        super.processMouseEvent(e)
    }

    override fun getToolTipText(event: MouseEvent): String? {
        val row = rowAt(event.point).takeIf { it >= 0 }?.let { rows.rows[it] } ?: return null
        val file = row.file.file
        val base = project.basePath?.let(file.fileSystem::findFileByPath)
        val path = base?.let { VfsUtilCore.getRelativePath(file, it) } ?: file.presentableUrl
        return StringUtil.escapeXmlEntities(path)
    }

    private class Renderer(project: Project) : JBPanel<Renderer>(BorderLayout()), ListCellRenderer<GradleRow> {
        private val heading = JBLabel()
        private val row = RowRenderer(project)

        init {
            add(heading, BorderLayout.NORTH)
            add(row, BorderLayout.CENTER)
        }

        fun headingHeight(list: JList<out GradleRow>, index: Int): Int {
            getListCellRendererComponent(list, list.model.getElementAt(index), index, false, false)
            return heading.preferredSize.height
        }

        override fun getListCellRendererComponent(
            list: JList<out GradleRow>, value: GradleRow, index: Int, selected: Boolean, hasFocus: Boolean,
        ): Component {
            background = list.background
            heading.isVisible = value.heading
            if (value.heading) {
                heading.font = JBFont.small().asBold()
                heading.foreground = UIUtil.getContextHelpForeground()
                heading.border = JBUI.Borders.empty(if (index == 0) 4 else 10, UIUtil.getListCellHPadding(), 3, 4)
                heading.text = listOfNotNull(value.build.name, value.build.place).joinToString("  ")
            }
            row.getListCellRendererComponent(list, value, index, selected, hasFocus)
            getAccessibleContext().accessibleName = with(value) { listOfNotNull(file.label, file.detail, build.name).joinToString(", ") }
            return this
        }
    }

    private class RowRenderer(private val project: Project) : ColoredListCellRenderer<GradleRow>() {
        private lateinit var list: JList<out GradleRow>
        private lateinit var value: GradleFile

        override fun customizeCellRenderer(list: JList<out GradleRow>, value: GradleRow, index: Int, selected: Boolean, hasFocus: Boolean) {
            this.list = list
            this.value = value.file
            // The colour of the selection says whether the list has the focus, as in the Project view.
            setPaintFocusBorder(false)
            fill(value.file.label, value.file.detail)
        }

        private fun fill(label: String, detail: String?) {
            val file = value.file
            icon = if (file.isValid) IconUtil.getIcon(file, 0, project) else null
            val status = if (file.isValid) FileStatusManager.getInstance(project).getStatus(file).color else null
            append(label, SimpleTextAttributes(SimpleTextAttributes.STYLE_PLAIN, status), true)
            SpeedSearchUtil.applySpeedSearchHighlighting(list, this, true, mySelected)
            val grey = if (mySelected) SimpleTextAttributes(SimpleTextAttributes.STYLE_PLAIN, mySelectionForeground) else SimpleTextAttributes.GRAYED_ATTRIBUTES
            detail?.let { appendWithClipping("  $it", grey, DefaultFragmentTextClipper.INSTANCE) }
        }

        /** Only here is the real width known. The size asked for has to stay that of the whole text. */
        override fun paintComponent(g: Graphics) {
            val excess = computePreferredSize(true).width - width
            if (excess > 0) {
                val metrics = getFontMetrics(font)
                val room = metrics.stringWidth(value.label) - excess
                val shorter = shorten(value.label, value.differsAtEnd) { metrics.stringWidth(it) <= room }
                clear()
                fill(shorter, null)
            }
            super.paintComponent(g)
        }
    }
}

/** [text] with as much of its end, or else its beginning, as [fits]. */
internal fun shorten(text: String, keepEnd: Boolean, fits: (String) -> Boolean): String {
    fun cut(kept: Int) = if (keepEnd) "\u2026" + text.takeLast(kept) else text.take(kept) + "\u2026"
    var low = 0
    var high = text.length - 1
    while (low < high) {
        val middle = (low + high + 1) / 2
        if (fits(cut(middle))) low = middle else high = middle - 1
    }
    return cut(low)
}
