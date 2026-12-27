package nz.adjmunro.toolbelt.modulemap

import com.intellij.ide.ui.LafManagerListener
import com.intellij.ide.ui.UISettings
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataKey
import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.actionSystem.UiDataProvider
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ReadConstraint
import com.intellij.openapi.application.constrainedReadAction
import com.intellij.openapi.externalSystem.importing.ImportSpecBuilder
import com.intellij.openapi.externalSystem.util.ExternalSystemUtil
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.pom.Navigatable
import com.intellij.psi.PsiManager
import com.intellij.ui.PopupHandler
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBPanel
import com.intellij.ui.components.ZoomableViewport
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import com.intellij.util.ui.launchOnShow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nz.adjmunro.toolbelt.canvas.CanvasSpeedSearch
import nz.adjmunro.toolbelt.canvas.MapView
import nz.adjmunro.toolbelt.canvas.PinchZoom
import nz.adjmunro.toolbelt.canvas.zoomButtons
import nz.adjmunro.toolbelt.gradlemodel.GradleChanges
import org.jetbrains.plugins.gradle.util.GradleConstants
import java.awt.BorderLayout
import kotlin.time.Duration.Companion.milliseconds

/** The tool window. It reads the modules while it is on screen, and does nothing while it is hidden. */
internal class ModuleMapPanel(private val project: Project, val canvas: MapCanvas = MapCanvas()) :
    JBPanel<ModuleMapPanel>(BorderLayout()), UiDataProvider, Disposable, ZoomableViewport by PinchZoom(canvas) {
    /** The last one read. Being the same again doesn't count as a change. */
    private val map = MutableStateFlow<ModuleMap?>(null)
    private val options = MutableStateFlow(MapOptions(ModuleMapSettings.getInstance().showTests, null, UIUtil.getLabelFont()))

    /** How long to wait for more changes. A branch switch or a sync comes as many of them. */
    internal var updateDelay = 300.milliseconds

    /** Only there while arrows are missing. The IDE says how the sync is going, and after a good one there is nothing to say. */
    internal val notice = ActionLink("Sync to see what plugins add") {
        ExternalSystemUtil.refreshProjects(ImportSpecBuilder(project, GradleConstants.SYSTEM_ID))
    }

    /** For the title bar. Making them also gives the canvas its keys. */
    val zoomButtons = zoomButtons(canvas, "nz.adjmunro.toolbelt.modulemap", this)

    /** Where to go back to once the whole map is shown again, if that wasn't fitted in. */
    private var viewOfAll: MapView? = null

    init {
        canvas.emptyText.text = "Reading the modules"
        canvas.onOpen = ::open
        CanvasSpeedSearch.install(canvas)
        PopupHandler.installPopupMenu(canvas, "nz.adjmunro.toolbelt.modulemap.Popup", "ToolbeltModuleMapPopup")
        add(canvas, BorderLayout.CENTER)
        notice.isVisible = false
        notice.font = JBFont.small()
        notice.border = JBUI.Borders.empty(4, 12, 6, 12)
        add(notice, BorderLayout.SOUTH)

        val bus = ApplicationManager.getApplication().messageBus.connect(this)
        bus.subscribe(ShowTestsListener.TOPIC, ShowTestsListener { on -> options.update { it.copy(withTests = on) } })
        // The size of the letters decides that of the boxes. Not JBFont, which changes its size by itself and so never seems new.
        bus.subscribe(LafManagerListener.TOPIC, LafManagerListener { options.update { it.copy(font = UIUtil.getLabelFont()) } })
    }

    fun start() {
        launchOnShow("Toolbelt module map") {
            launch {
                var isFirst = true
                GradleChanges.getInstance(project).changes.collect {
                    // The first map can't wait.
                    if (!isFirst) delay(updateDelay)
                    isFirst = false
                    map.value = withContext(Dispatchers.Default) {
                        constrainedReadAction(ReadConstraint.withDocumentsCommitted(project)) { readModuleMap(project) }
                    }
                }
            }
            combine(map.filterNotNull(), options, ::Pair).collectLatest { (map, options) ->
                val drawing = withContext(Dispatchers.Default) { draw(map, options) { ensureActive() } }
                withContext(Dispatchers.EDT) {
                    notice.isVisible = map.isIncomplete
                    show(drawing)
                }
                // The module it was about has gone.
                if (drawing.options.around != options.around) this@ModuleMapPanel.options.compareAndSet(options, drawing.options)
            }
        }
    }

    private fun show(drawing: MapDrawing) {
        val before = canvas.drawing.options.around
        val after = drawing.options.around
        canvas.emptyText.text = "No modules to show"
        if (before == null && after != null) viewOfAll = canvas.view.takeUnless { canvas.isFitted }
        canvas.show(drawing)
        if (before == after) return
        if (after == null) viewOfAll?.let { canvas.moveTo(it) } ?: canvas.fit() else canvas.fit()
    }

    // What the actions do

    /** The key of the module that the map is about, if it only shows what is connected. */
    val around: String? get() = options.value.around

    fun showOnlyConnected(key: String?) = options.update { it.copy(around = key) }

    private fun open(module: MapModule, goThere: Boolean) {
        val script = module.script?.takeIf { it.isValid } ?: return
        // As with a single click in the Project view, for those who use preview tabs.
        OpenFileDescriptor(project, script).setUsePreviewTab(UISettings.getInstance().openInPreviewTabIfPossible).navigate(goThere)
    }

    fun openSelected() {
        canvas.selectedModule()?.let { open(it, goThere = true) }
    }

    override fun uiDataSnapshot(sink: DataSink) {
        sink[CommonDataKeys.PROJECT] = project
        sink[PANEL] = this
        val module = canvas.selectedModule() ?: return
        sink[SELECTED] = module
        val script = module.script?.takeIf { it.isValid } ?: return
        sink[CommonDataKeys.VIRTUAL_FILE] = script
        sink[CommonDataKeys.NAVIGATABLE_ARRAY] = arrayOf<Navigatable>(OpenFileDescriptor(project, script))
        sink.lazy(CommonDataKeys.PSI_FILE) { script.takeIf { it.isValid }?.let(PsiManager.getInstance(project)::findFile) }
    }

    override fun dispose() = Unit

    companion object {
        val PANEL: DataKey<ModuleMapPanel> = DataKey.create("nz.adjmunro.toolbelt.modulemap.panel")
        val SELECTED: DataKey<MapModule> = DataKey.create("nz.adjmunro.toolbelt.modulemap.selected")
    }
}
