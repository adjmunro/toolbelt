package nz.adjmunro.toolbelt.verticalmap

import com.intellij.ide.ui.LafManagerListener
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.CommonShortcuts
import com.intellij.openapi.actionSystem.DataKey
import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.actionSystem.UiDataProvider
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.AnimatedIcon
import com.intellij.ui.ColoredListCellRenderer
import com.intellij.ui.PopupHandler
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.awt.RelativePoint
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBPanel
import com.intellij.ui.components.ZoomableViewport
import com.intellij.ui.speedSearch.SpeedSearchSupply
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nz.adjmunro.toolbelt.canvas.CanvasSpeedSearch
import nz.adjmunro.toolbelt.canvas.MapView
import nz.adjmunro.toolbelt.canvas.PinchZoom
import nz.adjmunro.toolbelt.canvas.zoomButtons
import nz.adjmunro.toolbelt.verticalmap.picture.AboutCode
import nz.adjmunro.toolbelt.verticalmap.picture.Aim
import nz.adjmunro.toolbelt.verticalmap.picture.Folds
import nz.adjmunro.toolbelt.verticalmap.picture.ItemKind
import nz.adjmunro.toolbelt.verticalmap.picture.MapPicture
import nz.adjmunro.toolbelt.verticalmap.picture.PictureItem
import nz.adjmunro.toolbelt.verticalmap.picture.VerticalCanvas
import nz.adjmunro.toolbelt.verticalmap.picture.keyOf
import nz.adjmunro.toolbelt.verticalmap.picture.picture
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.awt.Point
import java.util.concurrent.CancellationException
import javax.swing.JList
import kotlin.time.Duration

/** The coroutines of the tool window end with the project, or with the plugin. */
@Service(Service.Level.PROJECT)
internal class VerticalMapScope(val scope: CoroutineScope)

/** The tool window: the map, what there is to say about it, and the maps before and after it. Belongs to the EDT. */
internal class VerticalMapPanel(private val project: Project, val canvas: VerticalCanvas = VerticalCanvas()) :
    JBPanel<VerticalMapPanel>(BorderLayout()), UiDataProvider, Disposable, ZoomableViewport by PinchZoom(canvas) {
    private val scope = project.service<VerticalMapScope>().scope.let { CoroutineScope(it.coroutineContext + SupervisorJob(it.coroutineContext.job)) }

    /** A map with everything needed to show it again. */
    private class Entry(val start: Start, val map: VerticalMap, val about: AboutCode, val drawnAt: Long, var folds: Folds) {
        /** Null if it wasn't on screen yet, or if all of it is fitted in. */
        var view: MapView? = null
        var isFitted = false
        var selected: String? = null

        /** Until it has been on screen, since it became the current one, its zoom and selection are still to be put back. */
        var isToBeShown = true

        /** For the same map drawn again, which can be before [old] has been on screen. */
        fun takeOver(old: Entry) {
            view = old.view
            isFitted = old.isFitted
            selected = old.selected
            isToBeShown = old.isToBeShown
        }
    }

    private val history = MapHistory<Entry>(MOST_MAPS)
    private val entry: Entry? get() = history.current

    /** The map in sight, as the search gave it. An action asks for it on any thread. */
    @Volatile
    var map: VerticalMap? = null
        private set

    private var search: Job? = null
    private var searchingFor: String? = null
    private var painting: Job? = null
    private var opening: Job? = null

    /** What went wrong last, until something else happens. */
    private var trouble: String? = null
    private var count = 0L
    private var listening: Job? = null

    // What there is to say, below the map
    internal val outOfDate = ActionLink("May be out of date. Draw it again") { drawAgain() }
    internal val message = JBLabel()
    internal val cancel = ActionLink("Cancel") { cancelSearch() }
    private val bar = JBPanel<JBPanel<*>>(FlowLayout(FlowLayout.LEFT, JBUI.scale(8), 0))

    /** How long one search for what uses something may take. */
    internal var limit: Duration? = SEARCH_LIMIT

    /** The search itself. A test can let it fail. */
    internal var find: suspend (VirtualFile, Int, Duration?) -> VerticalMap? = { file, offset, limit -> verticalMap(project, file, offset, limit) }

    /** Asks which of several places to open. A test answers by itself. */
    internal var choose: (String, List<CodePlace>, Point, (CodePlace) -> Unit) -> Unit = ::showChoice

    /** Whether anyone can see the map, and a question on it. */
    internal var isInSight: () -> Boolean = { canvas.isShowing }

    /** For the title bar. Making them also gives the canvas its keys. */
    val zoomButtons = zoomButtons(canvas, "nz.adjmunro.toolbelt.verticalmap", this)

    private val cancelAction = object : DumbAwareAction() {
        override fun getActionUpdateThread() = ActionUpdateThread.EDT

        // While someone types to find something, this key ends that.
        override fun update(e: AnActionEvent) {
            e.presentation.isEnabled = search != null && SpeedSearchSupply.getSupply(canvas) == null
        }

        override fun actionPerformed(e: AnActionEvent) = cancelSearch()
    }

    init {
        canvas.onOpen = ::open
        canvas.onReveal = ::reveal
        CanvasSpeedSearch.install(canvas)
        PopupHandler.installPopupMenu(canvas, "nz.adjmunro.toolbelt.verticalmap.Popup", "ToolbeltVerticalMapPopup")
        // The nearest thing to the focus, so it comes before whatever else the IDE does at this key, but only during a search.
        cancelAction.registerCustomShortcutSet(CommonShortcuts.ESCAPE, this, this)
        add(canvas, BorderLayout.CENTER)
        for (part in listOf(message, outOfDate, cancel)) {
            part.font = JBFont.small()
            bar.add(part)
        }
        bar.border = JBUI.Borders.empty(4, 4, 6, 4)
        add(bar, BorderLayout.SOUTH)

        val bus = ApplicationManager.getApplication().messageBus.connect(this)
        // The size of the letters decides that of the boxes.
        bus.subscribe(LafManagerListener.TOPIC, LafManagerListener { entry?.let(::paint) })
        project.messageBus.connect(this).subscribe(DumbService.DUMB_MODE, object : DumbService.DumbModeListener {
            override fun enteredDumbMode() = tell()
            override fun exitDumbMode() = tell()
        })
        // Switched off, it knows nothing and listens to nothing.
        VerticalMapFeature.onToggle(this) { enabled -> if (!enabled) ApplicationManager.getApplication().invokeLater({ forget() }, { project.isDisposed }) }
        tell()
    }

    // Drawing

    /** Draws the map that starts at the caret. If there is nothing to start from, [onNothing] says so where the caret is. */
    fun draw(file: VirtualFile, offset: Int, onNothing: () -> Unit) = search(null) {
        val start = Start.at(project, file, offset)
        withContext(Dispatchers.EDT) { searchingFor = start?.name; tell() }
        if (start?.name != null && start.code != null && askForUser(start.name, start.code)) return@search
        if (start == null || !drawFrom(start)) withContext(Dispatchers.EDT) { onNothing() }
    }

    /** Draws a new map from a function or class of this one. */
    fun startFrom(name: String, code: CodePointer) = search(name) {
        if (!askForUser(name, code) && !drawFrom(Start(project, name, code))) withContext(Dispatchers.EDT) { trouble = "$name is gone" }
    }

    /** A data class is on many paths, so this asks which of the functions that use it is meant. False if it is none. */
    private suspend fun askForUser(name: String, code: CodePointer): Boolean {
        val users = usersOf(project, code).orEmpty()
        val places = placesOf(project, users).ifEmpty { return false }
        withContext(Dispatchers.EDT) {
            val start = { place: CodePlace -> startFrom(place.link.name.substringAfterLast('.'), place.link.code) }
            // Once this search has ended, or it would end the one that comes next.
            ApplicationManager.getApplication().invokeLater({
                // Someone who has hidden the map meanwhile doesn't want to hear of it any more.
                if (places.size == 1) start(places.single()) else if (isInSight()) choose("Start from what uses $name", places, Point(JBUI.scale(16), JBUI.scale(16)), start)
            }, { project.isDisposed })
        }
        return true
    }

    /** The same map again, in the place of the old one. */
    fun drawAgain(limit: Duration? = this.limit) {
        val old = entry ?: return
        search(old.start.name) { drawFrom(old.start, limit, old) }
    }

    private fun search(name: String?, action: suspend () -> Unit) {
        search?.cancel()
        listen()
        trouble = null
        searchingFor = name
        search = scope.launch {
            val job = coroutineContext.job
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger<VerticalMapPanel>().error("Can't draw the vertical map", e)
                withContext(Dispatchers.EDT) { trouble = "The search failed. The IDE's log says why" }
            } finally {
                ApplicationManager.getApplication().invokeLater({ if (search === job) searchEnded() }, { project.isDisposed })
            }
        }
        tell()
    }

    private fun searchEnded() {
        search = null
        tell()
    }

    fun cancelSearch() {
        search?.cancel()
        searchEnded()
    }

    /** Whether there was anything to start from. */
    private suspend fun drawFrom(start: Start, limit: Duration? = this.limit, old: Entry? = null): Boolean {
        val before = KotlinChanges.getInstance(project).count.value
        val found = start.find()
        val map = found?.let { (file, offset) -> find(file, offset, limit) }
        if (map == null) {
            if (old != null) withContext(Dispatchers.EDT) { trouble = "The code that this map starts from is gone" }
            return false
        }
        val about = AboutCode(functionsOn(project, map), conversionsOn(project, map))
        val new = Entry(start, map, about, before, Folds.of(map).let { if (old == null) it else it.openedLike(old.folds) })
        withContext(Dispatchers.EDT) {
            if (old != null && old === entry) {
                new.takeOver(old)
                history.replaceCurrent(new)
            } else {
                remember()
                history.add(new)
            }
            paint(new)
        }
        return true
    }

    /** Lays out [shown] and puts it on screen. */
    private fun paint(shown: Entry) = paint(shown) { show(shown, it) }

    private fun paint(shown: Entry, show: (MapPicture) -> Unit) {
        painting?.cancel()
        val font = UIUtil.getLabelFont()
        painting = scope.launch {
            val picture = withContext(Dispatchers.Default) { picture(shown.map, shown.folds, shown.about, font) { ensureActive() } }
            withContext(Dispatchers.EDT) { if (shown === entry) show(picture) }
        }
        tell()
    }

    private fun show(shown: Entry, picture: MapPicture) {
        val isNew = shown.isToBeShown
        if (isNew) canvas.select(null)
        canvas.show(picture)
        if (!isNew) return
        shown.isToBeShown = false
        shown.view?.let { canvas.moveTo(it) } ?: if (shown.isFitted) canvas.fit() else canvas.showFirst()
        shown.selected?.let(picture::indexOf)?.let { canvas.select(it) }
    }

    // Back and forward

    val canGoBack: Boolean get() = history.canGo(-1)
    val canGoForward: Boolean get() = history.canGo(1)

    fun go(steps: Int) {
        if (!history.canGo(steps)) return
        cancelSearch()
        trouble = null
        remember()
        history.go(steps)
        val shown = entry!!
        shown.isToBeShown = true
        paint(shown)
    }

    private fun remember() {
        // After two steps at once, the map in between never got on screen, and still has what it had.
        val leaving = entry?.takeIf { it.map === canvas.drawing.map } ?: return
        leaving.view = canvas.view.takeUnless { canvas.isFitted }
        leaving.isFitted = canvas.isFitted
        leaving.selected = canvas.selected
    }

    private fun forget() {
        search?.cancel()
        painting?.cancel()
        opening?.cancel()
        listening?.cancel()
        listening = null
        history.clear()
        trouble = null
        canvas.select(null)
        canvas.show(MapPicture.empty())
        searchEnded()
    }

    // What the map says about itself

    private fun listen() {
        if (listening != null) return
        listening = scope.launch {
            KotlinChanges.getInstance(project).count.collect { now -> withContext(Dispatchers.EDT) { count = now; tell() } }
        }
    }

    private fun tell() {
        val shown = entry
        map = shown?.map
        val isSearching = search != null
        val waiting = if (DumbService.isDumb(project)) "Waiting for indexing to finish" else "Drawing the map${searchingFor?.let { " of $it" }.orEmpty()}"
        val status = canvas.emptyText
        status.clear()
        if (isSearching) {
            status.appendText(waiting)
            status.appendLine("Cancel", SimpleTextAttributes.LINK_PLAIN_ATTRIBUTES) { cancelSearch() }
        } else {
            val help = listOf("Right-click a function or a class in a Kotlin file", "and choose \"Show Vertical Map\"")
            val lines = listOfNotNull(trouble) + help
            status.appendText(lines.first())
            lines.drop(1).forEach(status::appendLine)
        }
        message.icon = if (isSearching) AnimatedIcon.Default.INSTANCE else null
        message.text = when {
            isSearching -> waiting
            trouble != null -> trouble
            shown?.map?.leadsNowhere == true -> {
                val isScreen = shown.map.boxes.any { it.openedBy.isNotEmpty() }
                "Nothing here leads to ${if (isScreen) "network or storage" else "network, storage or a screen"}. This is only what is next to it"
            }
            else -> ""
        }
        message.isVisible = !message.text.isNullOrEmpty()
        cancel.isVisible = isSearching
        outOfDate.isVisible = !isSearching && shown != null && shown.drawnAt != count
        bar.isVisible = shown != null && (message.isVisible || outOfDate.isVisible)
        revalidate()
        canvas.repaint()
    }

    // What a click does

    private fun open(item: PictureItem, goThere: Boolean) {
        when (val aim = item.aim) {
            is Aim.Open -> change(aim.box) { it.open(aim.box) }
            is Aim.ListAll -> change(aim.box) { it.listAll(aim.box) }
            is Aim.Code -> openCode(item, goThere) { placesOf(project, aim.places) }
            Aim.KeepLooking -> drawAgain(limit = null)
            Aim.Nothing -> Unit
        }
    }

    private fun openCode(item: PictureItem, goThere: Boolean, find: suspend () -> List<CodePlace>) {
        opening?.cancel()
        opening = scope.launch {
            val places = find()
            withContext(Dispatchers.EDT) {
                trouble = if (places.isEmpty()) "${item.text} is gone" else null
                tell()
                when (places.size) {
                    0 -> Unit
                    1 -> places.single().open(project, goThere)
                    else -> choose(item.text, places, below(item)) { it.open(project, goThere) }
                }
            }
        }
    }

    private fun change(box: String, open: (Folds) -> Folds) {
        val shown = entry ?: return
        shown.folds = open(shown.folds)
        trouble = null
        // The line that was clicked goes.
        canvas.select(canvas.drawing.indexOf(keyOf(box)))
        paint(shown) { picture ->
            // Right after Back or Forward, the map hasn't been on screen yet.
            if (shown.isToBeShown) show(shown, picture) else canvas.showOpened(picture, box)
            if (canvas.selectedItem() == null) canvas.select(picture.indexOf(keyOf(shown.folds.placeOf(box) ?: box)))
        }
    }

    /** What was opened at the selected box, or with it, and can close again. */
    val openingOfSelected: Folds.Opening? get() {
        val item = canvas.selectedItem() ?: return null
        return canvas.drawing.boxes.getOrNull(item.owner)?.let { canvas.drawing.folds?.lastOpeningOf(it.name) }
    }

    fun closeSelected() {
        val opening = openingOfSelected ?: return
        // A folded part takes the place of the box that was clicked.
        val at = if (opening is Folds.Opening.OfPart) canvas.selectedItem()?.let { canvas.drawing.boxes[it.owner].name } else null
        change(at ?: opening.at) { it.close(opening) }
    }

    private fun reveal(spot: MapSpot) {
        val shown = entry ?: return
        shown.folds = shown.folds.openTo(spot)
        val before = canvas.view
        paint(shown) { picture ->
            val wasFitted = canvas.isFitted
            show(shown, picture)
            // Too small to read, if there is a lot more on it now.
            if (wasFitted) canvas.keepReadable(before)
            picture.itemOf(spot)?.let { canvas.select(it, isScrolling = true) }
        }
    }

    // What the menu does

    /** The function or class that is selected, if a map can start from it, or from what uses it. */
    val startOfSelected: Pair<String, CodePointer>? get() = canvas.selectedItem()?.let { item ->
        if (item.kind != ItemKind.BOX && item.kind != ItemKind.FUNCTION && item.kind != ItemKind.DATA) return@let null
        (item.aim as? Aim.Code)?.places?.firstOrNull()?.let { item.text.removeSuffix("()") to it.code }
    }

    /** Where DI says how to make the selected class, if that is more than its label says. */
    val definitionsOfSelected: List<CodeLink> get() = selectedBox()?.let { it.labels + it.passedOnBy }?.takeIf { it.size > 1 }.orEmpty()

    fun open(link: CodeLink) {
        canvas.selectedItem()?.let { openCode(it, goThere = true) { placesOf(project, listOf(link)) } }
    }

    val hasInterface: Boolean get() = selectedBox()?.interfaces?.isNotEmpty() == true

    fun openSelected() {
        canvas.selectedItem()?.let { open(it, goThere = true) }
    }

    /** While the IDE is indexing, nobody knows which one it is. */
    val canOpenInterface: Boolean get() = hasInterface && !DumbService.isDumb(project)

    fun openInterface() {
        if (!canOpenInterface) return
        val item = canvas.selectedItem() ?: return
        val box = selectedBox() ?: return
        openCode(item, goThere = true) { interfacesOf(project, box, if (item.kind == ItemKind.FUNCTION) item.spots.single().function else null) }
    }

    private fun selectedBox(): MapBox? = canvas.selectedItem()?.takeIf { it.kind == ItemKind.BOX || it.kind == ItemKind.INTERFACE || it.kind == ItemKind.FUNCTION }
        ?.let { canvas.drawing.boxes[it.owner].boxes.singleOrNull() }

    private fun below(item: PictureItem): Point = canvas.view.toScreen(item.box).let { Point(it.x.toInt(), it.bottom.toInt()) }

    private fun showChoice(title: String, places: List<CodePlace>, at: Point, onChosen: (CodePlace) -> Unit) {
        JBPopupFactory.getInstance().createPopupChooserBuilder(places).setTitle(title)
            .setRenderer(object : ColoredListCellRenderer<CodePlace>() {
                override fun customizeCellRenderer(list: JList<out CodePlace>, value: CodePlace, index: Int, selected: Boolean, hasFocus: Boolean) {
                    append(value.text)
                    append("  ${value.location}", SimpleTextAttributes.GRAYED_ATTRIBUTES)
                }
            })
            .setNamerForFiltering { it.text }
            .setItemChosenCallback { onChosen(it) }
            .createPopup().show(RelativePoint(canvas, at))
    }

    override fun uiDataSnapshot(sink: DataSink) {
        sink[CommonDataKeys.PROJECT] = project
        sink[PANEL] = this
        val code = (canvas.selectedItem()?.aim as? Aim.Code)?.places?.firstOrNull()?.code ?: return
        sink.lazy(CommonDataKeys.VIRTUAL_FILE) { code.virtualFile?.takeIf { it.isValid } }
        sink.lazy(CommonDataKeys.PSI_ELEMENT) { code.element }
    }

    override fun dispose() = scope.cancel()

    companion object {
        val PANEL: DataKey<VerticalMapPanel> = DataKey.create("nz.adjmunro.toolbelt.verticalmap.panel")

        /** How many maps Back can return to. */
        private const val MOST_MAPS = 30
    }
}
