package dev.toolbelt.brackets

import com.intellij.codeInsight.daemon.impl.indentGuide.IndentGuidePassFilter
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.editor.IndentGuideDescriptor
import com.intellij.openapi.editor.markup.CustomHighlighterRenderer
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.psi.PsiDocumentManager

/**
 * Keeps the IDE from computing its own guides where ours are shown, without touching the user's "Show indent
 * guides" setting.
 *
 * The hook is internal API, but it exists for plugins with their own guides. The public way is to switch
 * the setting off in each editor. That can't be undone cleanly: an editor that was given its own value stops
 * following the user's setting until it is reopened.
 */
class PlatformGuidesFilter : IndentGuidePassFilter {
    override fun shouldRunIndentsPass(editor: Editor): Boolean = !PlatformGuides.replacedIn(editor)

    override fun shouldShowIndentGuide(editor: Editor, descriptor: IndentGuideDescriptor): Boolean = true
}

/** The IDE's guides already in an editor, from before ours took over or from its on-disk cache. */
class PlatformGuides(private val editor: Editor) {
    private val hidden = ArrayList<Pair<RangeHighlighter, CustomHighlighterRenderer>>()

    fun hide() {
        for (highlighter in editor.markupModel.allHighlighters) {
            val renderer = highlighter.customRenderer?.takeIf { it.javaClass.name.startsWith(IDE_GUIDES) } ?: continue
            hidden += highlighter to renderer
            highlighter.customRenderer = null
        }
    }

    /**
     * Gives the guides back rather than having deleted them. The IDE skips its pass when the text hasn't
     * changed since the last run, so deleted ones would stay away until the next edit.
     */
    fun restore() {
        for ((highlighter, renderer) in hidden) {
            if (highlighter.isValid && highlighter.customRenderer == null) highlighter.customRenderer = renderer
        }
        hidden.clear()
    }

    companion object {
        // By name, because the renderer classes are internal. If they move, guides double up but nothing breaks.
        private const val IDE_GUIDES = "com.intellij.codeInsight.daemon.impl.indentGuide."

        /**
         * Main editors, and text fields with code in them, which have no kind of their own. A diff viewer
         * can show the same document, highlighters included, but keeps the IDE's look.
         */
        fun takesGuides(editor: Editor): Boolean =
            editor.editorKind == EditorKind.MAIN_EDITOR || editor.editorKind == EditorKind.UNTYPED

        fun replacedIn(editor: Editor): Boolean {
            if (!BracketsFeature.isEnabled || !takesGuides(editor)) return false
            val settings = BracketsSettings.getInstance().state
            if (!settings.guides || !settings.fits(editor.document)) return false
            val project = editor.project ?: return false
            val file = PsiDocumentManager.getInstance(project).getPsiFile(editor.document) ?: return false
            return BracketGrammar.of(file) != null
        }
    }
}
