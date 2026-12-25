package nz.adjmunro.toolbelt.brackets

import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.colors.EditorColorsListener
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.event.CaretEvent
import com.intellij.openapi.editor.event.CaretListener
import com.intellij.openapi.editor.event.VisibleAreaEvent
import com.intellij.openapi.editor.event.VisibleAreaListener
import com.intellij.openapi.editor.ex.DocumentEx
import com.intellij.openapi.editor.impl.DocumentMarkupModel
import com.intellij.openapi.editor.markup.HighlighterLayer as Layers
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.MarkupModel
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.util.Key
import com.intellij.psi.PsiFile
import java.util.Collections
import java.util.WeakHashMap
import nz.adjmunro.toolbelt.core.FeatureToggleListener

/** What is on screen for one document, in every editor that shows it. */
class ShownDocument(
    val model: BracketModel,
    /** [sequenceOf] the document when its highlighters last matched [model]. */
    val sequence: Int,
    val settings: BracketsSettings.Data,
    val tabSize: Int,
    val brackets: HighlighterLayer,
    val guides: HighlighterLayer,
)

/** Owns every highlighter of the feature in one project, and removes them all when it goes. */
@Service(Service.Level.PROJECT)
class BracketsService(private val project: Project) : Disposable {
    /** Every document with highlighters of ours, open or not. */
    private val documents: MutableSet<Document> = Collections.newSetFromMap(WeakHashMap())

    /** Guards the document-wide highlighters. Passes of two split editors may want to change them at once. */
    private val lock = Any()
    private var disposed = false

    /**
     * What the listeners below work with. While the plugin is unloaded they can still be called, when the settings
     * service is already gone.
     */
    @Volatile
    private var settings = BracketsSettings.getInstance().state

    private inner class DocumentPainter(
        document: Document,
        private val add: (MarkupModel, start: Int, end: Int, depth: Int) -> RangeHighlighter,
        private val setDepth: (RangeHighlighter, depth: Int) -> Unit,
    ) : HighlighterLayer.Painter {
        private val markup = DocumentMarkupModel.forDocument(document, project, true)

        override fun create(start: Int, end: Int, style: Int) = add(markup, start, end, style)

        override fun restyle(highlighter: RangeHighlighter, style: Int) = highlighter.also { setDepth(it, style) }

        override fun remove(highlighter: RangeHighlighter) = markup.removeHighlighter(highlighter)
    }

    init {
        val factory = EditorFactory.getInstance()
        factory.eventMulticaster.addCaretListener(object : CaretListener {
            override fun caretPositionChanged(event: CaretEvent) {
                if (event.caret == event.editor.caretModel.primaryCaret) {
                    withCurrent(event.editor) { scope, document -> scope.caretMoved(document, settings) }
                }
            }
        }, this)
        factory.eventMulticaster.addVisibleAreaListener(object : VisibleAreaListener {
            override fun visibleAreaChanged(event: VisibleAreaEvent) {
                withCurrent(event.editor) { scope, document -> scope.scrolled(document, settings) }
            }
        }, this)
        project.messageBus.connect(this).subscribe(EditorColorsManager.TOPIC, EditorColorsListener {
            for (editor in editors()) recolour(editor, settings)
        })
    }

    /**
     * Brings the document's highlighters up to date. Runs off the EDT in a read action, as the IDE does for its
     * own highlighting. Thousands of highlighters take over 100 ms on the EDT when a large file opens.
     */
    fun update(file: PsiFile, editor: Editor) {
        val document = editor.document
        val settings = BracketsSettings.getInstance().state.also { this.settings = it }
        val tabSize = editor.settings.getTabSize(project)
        fun ShownDocument.isCurrent() =
            model.stamp == document.modificationStamp && this.settings == settings && this.tabSize == tabSize

        // The daemon also restarts when nothing in this file changed, and a split shows a document twice.
        val sequence = sequenceOf(document)
        val known = shown(document)?.takeIf { it.isCurrent() }
        if (known?.sequence == sequence) return
        // Undo gives the text its old stamp back, so the old model fits again. The highlighters that went with the
        // deleted text do not come back by themselves.
        val model = known?.model ?: BracketScanner.scan(file, document, settings, tabSize)
        synchronized(lock) {
            if (disposed || !BracketsFeature.isEnabled) return
            val old = shown(document)
            if (old?.isCurrent() == true && old.sequence == sequence) return
            val brackets = (old?.brackets ?: HighlighterLayer.EMPTY)
                .changeTo(model.brackets, bracketPainter(document), ProgressManager::checkCanceled)
            val guides = if (brackets.cancelled != null) null else (old?.guides ?: HighlighterLayer.EMPTY)
                .changeTo(model.guides, guidePainter(document), ProgressManager::checkCanceled)
            val cancelled = brackets.cancelled ?: guides?.cancelled
            documents += document
            DocumentMarkupModel.forDocument(document, project, true).putUserData(
                SHOWN,
                ShownDocument(
                    if (cancelled == null) model else BracketModel.empty(NO_STAMP),
                    sequence,
                    settings,
                    tabSize,
                    brackets.layer,
                    guides?.layer ?: old?.guides ?: HighlighterLayer.EMPTY,
                ),
            )
            if (cancelled != null) throw cancelled
        }
    }

    /** Call on the EDT after [update]. */
    fun updateScopes(document: Document) {
        for (editor in EditorFactory.getInstance().getEditors(document, project)) refresh(editor)
    }

    private fun bracketPainter(document: Document) = DocumentPainter(
        document,
        { markup, start, end, depth ->
            markup.addRangeHighlighter(BracketColors.KEYS[depth], start, end, LAYER, HighlighterTargetArea.EXACT_RANGE)
        },
        { highlighter, depth -> highlighter.setTextAttributesKey(BracketColors.KEYS[depth]) },
    )

    private fun guidePainter(document: Document) = DocumentPainter(
        document,
        { markup, start, end, depth ->
            markup.addRangeHighlighter(null, start, end, 0, HighlighterTargetArea.EXACT_RANGE)
                .apply { customRenderer = GuideRenderer.of(depth) }
        },
        { highlighter, depth -> highlighter.customRenderer = GuideRenderer.of(depth) },
    )

    private fun refresh(editor: Editor) {
        if (!PlatformGuides.takesGuides(editor) || shown(editor.document) == null) return
        val guides = EditorScope.getOrCreate(editor).platformGuides
        if (PlatformGuides.replacedIn(editor)) guides.hide() else guides.restore()
        withCurrent(editor) { scope, document -> scope.refresh(document, settings) }
    }

    /**
     * Lives on the markup model, next to the highlighters it describes. It goes when they go, and a file that
     * is closed and opened again still has its colours.
     */
    private fun shown(document: Document): ShownDocument? =
        DocumentMarkupModel.forDocument(document, project, false)?.getUserData(SHOWN)

    private fun recolour(editor: Editor, settings: BracketsSettings.Data) {
        // In a document edited since the last pass there is nothing to fade by yet. The next pass fades it afresh.
        EditorScope.of(editor)?.takeIf { editor.project === project }?.clearFading()
        withCurrent(editor) { scope, document -> scope.refresh(document, settings) }
    }

    /** Runs [action] if [editor] is ours and nobody typed since the last scan. The next pass catches up. */
    private inline fun withCurrent(editor: Editor, action: (EditorScope, ShownDocument) -> Unit) {
        val scope = EditorScope.of(editor) ?: return
        if (editor.project !== project) return
        val document = shown(editor.document) ?: return
        if (document.model.stamp == editor.document.modificationStamp) action(scope, document)
    }

    private fun clearAll() {
        for (editor in editors()) EditorScope.remove(editor)
        synchronized(lock) {
            for (document in documents) {
                val old = shown(document) ?: continue
                old.brackets.changeTo(Ranges.EMPTY, bracketPainter(document))
                old.guides.changeTo(Ranges.EMPTY, guidePainter(document))
                DocumentMarkupModel.forDocument(document, project, false).putUserData(SHOWN, null)
            }
            documents.clear()
        }
    }

    private fun editors(): List<Editor> = EditorFactory.getInstance().allEditors.filter { it.project === project }

    private fun settingsChanged() {
        if (!BracketsFeature.isEnabled) {
            clearAll()
        } else {
            // What the caret decides shows at once. The rest follows with the restarted daemon.
            val settings = BracketsSettings.getInstance().state.also { this.settings = it }
            for (editor in editors()) {
                recolour(editor, settings)
                // Before the restart, so that the IDE's pass finds its guides ready to be brought up to date.
                if (!PlatformGuides.replacedIn(editor)) EditorScope.of(editor)?.platformGuides?.restore()
                editor.contentComponent.repaint()
            }
        }
        DaemonCodeAnalyzer.getInstance(project).restart("Toolbelt brackets settings changed")
    }

    override fun dispose() {
        synchronized(lock) { disposed = true }
        // Only the plugin being unloaded leaves editors behind. A closing project takes its own with it.
        if (project.isOpen) clearAll()
    }

    companion object {
        private const val NO_STAMP = -1L
        private val SHOWN = Key.create<ShownDocument>("nz.adjmunro.toolbelt.brackets.shown")

        /** Grows with every change and, unlike the modification stamp, never goes back on undo. */
        private fun sequenceOf(document: Document): Int = (document as? DocumentEx)?.modificationSequence ?: 0

        /** Above the language plugins' own semantic colours, below warnings and the matched brace. */
        const val LAYER: Int = Layers.ADDITIONAL_SYNTAX + 10

        /** Shows the current settings and the feature's switch in every open editor. Call it on the EDT. */
        fun refreshAll() {
            ApplicationManager.getApplication().assertIsDispatchThread()
            for (project in ProjectManager.getInstance().openProjects) {
                if (!project.isDisposed) project.service<BracketsService>().settingsChanged()
            }
        }
    }
}

class BracketsSwitchListener : FeatureToggleListener {
    override fun featureToggled(featureId: String, enabled: Boolean) {
        if (featureId == BracketsFeature.id) BracketsService.refreshAll()
    }
}
