package nz.adjmunro.toolbelt.expectactual

import com.intellij.icons.AllIcons
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.DataKey
import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.actionSystem.UiDataProvider
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.psi.SmartPsiElementPointer
import com.intellij.ui.ColoredTableCellRenderer
import com.intellij.ui.CollectionComboBoxModel
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.PopupHandler
import com.intellij.ui.ScrollPaneFactory
import com.intellij.ui.SearchTextField
import com.intellij.ui.dsl.listCellRenderer.textListCellRenderer
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBPanel
import com.intellij.ui.table.JBTable
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.launchOnShow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import java.awt.BorderLayout
import java.awt.Component
import java.awt.FlowLayout
import java.awt.event.ActionEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.AbstractAction
import javax.swing.JTable
import javax.swing.KeyStroke
import javax.swing.ListSelectionModel
import javax.swing.SwingConstants
import javax.swing.event.DocumentEvent
import javax.swing.table.AbstractTableModel
import javax.swing.table.DefaultTableCellRenderer

/** The tool window: filters above, one row per expect and one column per target below. */
internal class ExpectActualPanel(private val project: Project) : JBPanel<ExpectActualPanel>(BorderLayout()), UiDataProvider, Disposable {
    val model = ExpectActualModel(project, this)

    private val nameField = SearchTextField(false)
    private val modules = CollectionComboBoxModel<String?>(mutableListOf(null), null)
    private val moduleBox = ComboBox(modules)
    private val missingOnlyBox = JBCheckBox("Missing only")
    private val status = JBLabel()
    private val tableModel = ExpectTableModel()
    val table = JBTable(tableModel)

    private var state = ExpectActualState(ExpectActualState.Phase.SCANNING)
    private var updatingFilters = false
    /** Set while the panel is on screen. Tests have no screen, so they set their own. */
    internal var uiScope: CoroutineScope? = null

    val filter: RowFilter get() = RowFilter(nameField.text, modules.selected, missingOnlyBox.isSelected)
    val selectedRows: List<ExpectRow> get() = table.selectedRows.toList().mapNotNull(tableModel.rows::getOrNull)

    init {
        nameField.textEditor.emptyText.text = "Name"
        nameField.textEditor.columns = 18
        nameField.addDocumentListener(object : DocumentAdapter() {
            override fun textChanged(e: DocumentEvent) = applyFilter()
        })
        moduleBox.renderer = textListCellRenderer("All modules") { it }
        moduleBox.addActionListener { applyFilter() }
        missingOnlyBox.addActionListener { applyFilter() }

        val filters = JBPanel<JBPanel<*>>(FlowLayout(FlowLayout.LEFT, JBUI.scale(6), JBUI.scale(3)))
        listOf(nameField, moduleBox, missingOnlyBox).forEach(filters::add)
        val top = JBPanel<JBPanel<*>>(BorderLayout()).apply {
            border = JBUI.Borders.customLineBottom(JBUI.CurrentTheme.ToolWindow.borderColor())
            add(filters, BorderLayout.CENTER)
        }
        val actions = ActionManager.getInstance()
        (actions.getAction("nz.adjmunro.toolbelt.expectactual.Toolbar") as? ActionGroup)?.let { group ->
            val toolbar = actions.createActionToolbar("ToolbeltExpectActual", group, true)
            toolbar.targetComponent = this
            top.add(toolbar.component, BorderLayout.EAST)
        }

        setUpTable()
        status.border = JBUI.Borders.empty(3, 8)
        add(top, BorderLayout.NORTH)
        add(ScrollPaneFactory.createScrollPane(table, true), BorderLayout.CENTER)
        add(status, BorderLayout.SOUTH)
        show(state)
    }

    /** Loads while the panel is on screen, and stops when it is hidden. */
    fun start() {
        launchOnShow("Toolbelt expect and actual coverage") {
            uiScope = this
            launch(Dispatchers.Default) { model.run() }
            model.state.collect(::show)
        }
    }

    fun show(newState: ExpectActualState) {
        state = newState
        updateModules()
        applyFilter()
        table.setPaintBusy(newState.phase == ExpectActualState.Phase.SCANNING)
    }

    /** Clears the other filters, so the declaration can't stay hidden. */
    fun filterByName(name: String) {
        updatingFilters = true
        try {
            modules.selectedItem = null
            missingOnlyBox.isSelected = false
            nameField.text = name
        } finally {
            updatingFilters = false
        }
        applyFilter()
    }

    fun setFilter(filter: RowFilter) {
        filterByName(filter.name)
        modules.selectedItem = filter.gradleProject
        missingOnlyBox.isSelected = filter.missingOnly
        applyFilter()
    }

    fun markdown(): String = MarkdownExport.render(tableModel.rows, state.rows.size, filter)

    fun hasRows(): Boolean = tableModel.rows.isNotEmpty()

    override fun uiDataSnapshot(sink: DataSink) {
        sink[PANEL] = this
    }

    override fun dispose() = Unit

    private fun updateModules() {
        val names = listOf(null) + state.rows.mapTo(sortedSetOf()) { it.gradleProject }
        if (modules.items == names) return
        val selected = modules.selected
        updatingFilters = true
        try {
            modules.replaceAll(names)
            modules.selectedItem = selected.takeIf { it in names }
        } finally {
            updatingFilters = false
        }
    }

    private fun applyFilter() {
        if (updatingFilters) return
        val rows = filter.apply(state.rows)
        val targets = targetsOf(rows)
        if (rows != tableModel.rows || targets != tableModel.targets) {
            val selected = selectedRows.mapTo(HashSet()) { it.declaration }
            val sameColumns = targets == tableModel.targets
            tableModel.set(rows, targets)
            if (!sameColumns) setColumnWidths()
            rows.forEachIndexed { index, row -> if (row.declaration in selected) table.addRowSelectionInterval(index, index) }
        }
        updateTexts(rows.size)
    }

    private fun updateTexts(shown: Int) {
        val total = state.rows.size
        val counts = "$shown of $total shown, ${state.rows.count { it.isMissing }} missing an actual"
        val note = when (state.phase) {
            ExpectActualState.Phase.INDEXING -> "Waiting for indexing to finish"
            ExpectActualState.Phase.SYNCING -> "Waiting for the Gradle sync to finish"
            ExpectActualState.Phase.NOT_SYNCED -> "Sync the project with Gradle to see its targets"
            ExpectActualState.Phase.SCANNING -> "Finding expect declarations"
            ExpectActualState.Phase.CANCELLED -> "Scan cancelled. Refresh to start again"
            ExpectActualState.Phase.READY -> null
        }
        status.text = listOfNotNull(note, counts.takeIf { total > 0 }).joinToString(". ")
        table.emptyText.text = note ?: if (total == 0) "No expect declarations" else "Nothing matches the filters"
    }

    private fun setUpTable() {
        table.setShowGrid(false)
        table.autoResizeMode = JTable.AUTO_RESIZE_OFF
        table.selectionModel.selectionMode = ListSelectionModel.MULTIPLE_INTERVAL_SELECTION
        table.tableHeader.reorderingAllowed = false
        table.setDefaultRenderer(ExpectRow::class.java, DeclarationRenderer())
        table.setDefaultRenderer(String::class.java, ModuleRenderer())
        table.setDefaultRenderer(RowCell::class.java, TargetRenderer())
        setColumnWidths()

        table.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                if (e.button != MouseEvent.BUTTON1 || e.isShiftDown || e.isControlDown || e.isMetaDown) return
                val row = tableModel.rows.getOrNull(table.rowAtPoint(e.point)) ?: return
                val actual = tableModel.cellAt(row, table.columnAtPoint(e.point))?.actual
                when {
                    actual != null -> if (e.clickCount == 1) open(actual)
                    e.clickCount == 2 -> open(row.declaration)
                }
            }
        })
        PopupHandler.installPopupMenu(table, "nz.adjmunro.toolbelt.expectactual.Popup", "ToolbeltExpectActualPopup")
        table.getInputMap(WHEN_FOCUSED).put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "openExpect")
        table.actionMap.put("openExpect", object : AbstractAction() {
            override fun actionPerformed(e: ActionEvent) = openSelected()
        })
    }

    fun openSelected() {
        selectedRows.firstOrNull()?.let { open(it.declaration) }
    }

    private fun open(pointer: SmartPsiElementPointer<KtDeclaration>) = launch {
        val target = readAction {
            val element = pointer.element ?: return@readAction null
            val file = element.containingFile.virtualFile ?: return@readAction null
            val offset = ((element as? KtNamedDeclaration)?.nameIdentifier ?: element).textRange.startOffset
            OpenFileDescriptor(project, file, offset)
        }
        withContext(Dispatchers.EDT) { target?.navigate(true) }
    }

    /** Runs [action] off the EDT, as long as the panel stays on screen. */
    fun launch(action: suspend () -> Unit) {
        uiScope?.launch(Dispatchers.Default) { action() }
    }

    private fun setColumnWidths() {
        val header = table.getFontMetrics(table.tableHeader.font)
        for (index in 0 until table.columnModel.columnCount) {
            val column = table.columnModel.getColumn(index)
            column.preferredWidth = when (index) {
                0 -> JBUI.scale(380)
                1 -> moduleColumnWidth()
                else -> maxOf(JBUI.scale(64), header.stringWidth(tableModel.getColumnName(index)) + JBUI.scale(18))
            }
        }
    }

    /** Wide enough for the longest one, within reason. */
    private fun moduleColumnWidth(): Int {
        val text = table.getFontMetrics(table.font)
        val longest = tableModel.rows.maxOfOrNull { text.stringWidth("${it.gradleProject}  ${it.sourceSet}") } ?: 0
        return (longest + JBUI.scale(18)).coerceIn(JBUI.scale(170), JBUI.scale(320))
    }

    private class DeclarationRenderer : ColoredTableCellRenderer() {
        override fun customizeCellRenderer(table: JTable, value: Any?, selected: Boolean, hasFocus: Boolean, row: Int, column: Int) {
            val expect = value as? ExpectRow ?: return
            icon = when (expect.kind) {
                ExpectKind.FUNCTION -> AllIcons.Nodes.Function
                ExpectKind.PROPERTY -> AllIcons.Nodes.Property
                ExpectKind.CLASS -> AllIcons.Nodes.Class
            }
            append(expect.label)
            append("  ${expect.file.name}:${expect.line}", SimpleTextAttributes.GRAYED_ATTRIBUTES)
            toolTipText = "${expect.signature}  ${expect.path}:${expect.line}"
        }
    }

    private class ModuleRenderer : ColoredTableCellRenderer() {
        override fun customizeCellRenderer(table: JTable, value: Any?, selected: Boolean, hasFocus: Boolean, row: Int, column: Int) {
            val expect = (table.model as ExpectTableModel).rows.getOrNull(row) ?: return
            append(expect.gradleProject)
            append("  ${expect.sourceSet}", SimpleTextAttributes.GRAYED_ATTRIBUTES)
        }
    }

    private class TargetRenderer : DefaultTableCellRenderer() {
        init {
            horizontalAlignment = SwingConstants.CENTER
        }

        override fun getTableCellRendererComponent(table: JTable, value: Any?, selected: Boolean, focus: Boolean, row: Int, column: Int): Component {
            super.getTableCellRendererComponent(table, null, selected, false, row, column)
            val cell = value as? RowCell
            val target = table.getColumnName(column)
            icon = when (cell?.state) {
                CellState.PRESENT -> AllIcons.General.InspectionsOK
                CellState.INCOMPLETE -> AllIcons.General.Warning
                CellState.MISSING -> AllIcons.General.Error
                CellState.OPTIONAL, null -> null
            }
            text = if (cell?.state == CellState.OPTIONAL) "optional" else null
            toolTipText = when (cell?.state) {
                CellState.PRESENT -> "$target: actual in ${cell.sourceSet}"
                CellState.INCOMPLETE -> "$target: the class in ${cell.sourceSet} lacks ${cell.missingMembers.joinToString(", ")}"
                CellState.MISSING -> "$target: no actual"
                CellState.OPTIONAL -> "$target: no actual, and none needed"
                null -> null
            }
            // Screen readers get no text from an icon.
            getAccessibleContext().accessibleName = toolTipText ?: "$target: not applicable"
            return this
        }
    }

    companion object {
        val PANEL: DataKey<ExpectActualPanel> = DataKey.create("nz.adjmunro.toolbelt.expectactual.panel")
    }
}

internal class ExpectTableModel : AbstractTableModel() {
    var rows: List<ExpectRow> = emptyList()
        private set
    var targets: List<String> = emptyList()
        private set

    fun set(newRows: List<ExpectRow>, newTargets: List<String>) {
        val sameColumns = newTargets == targets
        rows = newRows
        targets = newTargets
        if (sameColumns) fireTableDataChanged() else fireTableStructureChanged()
    }

    fun cellAt(row: ExpectRow, column: Int): RowCell? = targets.getOrNull(column - FIXED)?.let(row.cells::get)

    override fun getRowCount(): Int = rows.size
    override fun getColumnCount(): Int = FIXED + targets.size

    override fun getColumnName(column: Int): String = when (column) {
        0 -> "Declaration"
        1 -> "Module"
        else -> targets[column - FIXED]
    }

    override fun getColumnClass(column: Int): Class<*> = when (column) {
        0 -> ExpectRow::class.java
        1 -> String::class.java
        else -> RowCell::class.java
    }

    override fun getValueAt(row: Int, column: Int): Any? = when (column) {
        0 -> rows[row]
        1 -> rows[row].gradleProject
        else -> cellAt(rows[row], column)
    }

    private companion object {
        const val FIXED = 2
    }
}
