package dev.toolbelt.mismatch

import com.intellij.codeHighlighting.Pass
import com.intellij.codeHighlighting.TextEditorHighlightingPass
import com.intellij.codeHighlighting.TextEditorHighlightingPassFactory
import com.intellij.codeHighlighting.TextEditorHighlightingPassFactoryRegistrar
import com.intellij.codeHighlighting.TextEditorHighlightingPassRegistrar
import com.intellij.codeInsight.daemon.impl.analysis.HighlightingLevelManager
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiFile
import org.jetbrains.kotlin.psi.KtCodeFragment
import org.jetbrains.kotlin.psi.KtFile

/**
 * Collects the hints off the EDT and puts them all in place at once. The daemon only applies the result if the
 * code hasn't changed meanwhile, so the old hints stay until the new ones are right.
 */
class MismatchPass(private val file: KtFile, private val editor: Editor) :
    TextEditorHighlightingPass(file.project, editor.document, false) {

    private var hints: List<LineHint> = emptyList()

    override fun doCollectInformation(progress: ProgressIndicator) {
        // The Kotlin highlighter shows no errors in these cases, and a hint without its error would puzzle.
        val shown = MismatchFeature.isEnabled && HighlightingLevelManager.getInstance(myProject).shouldHighlight(file)
        hints = if (shown) LineHint.of(MismatchFinder.find(file), myDocument, MismatchSettings.getInstance().state) else emptyList()
    }

    override fun doApplyInformationToEditor() = MismatchInlays.show(editor, hints)
}

class MismatchPassFactory : TextEditorHighlightingPassFactory, TextEditorHighlightingPassFactoryRegistrar {
    override fun registerHighlightingPassFactory(registrar: TextEditorHighlightingPassRegistrar, project: Project) {
        // After the Kotlin highlighter, which leaves the diagnostics in the Analysis API's cache.
        registrar.registerTextEditorHighlightingPass(this, intArrayOf(Pass.UPDATE_ALL), null, false, -1)
    }

    override fun createHighlightingPass(file: PsiFile, editor: Editor): TextEditorHighlightingPass? = when {
        !MismatchFeature.isEnabled -> null
        editor.editorKind in NOT_SOURCE || editor.isOneLineMode -> null
        file !is KtFile || file is KtCodeFragment || file.isCompiled -> null
        // The Kotlin highlighter skips the slow checks in this mode. A full run follows.
        HighlightingLevelManager.getInstance(file.project).runEssentialHighlightingOnly(file) -> null
        else -> MismatchPass(file, editor)
    }

    private companion object {
        val NOT_SOURCE = setOf(EditorKind.CONSOLE, EditorKind.PREVIEW, EditorKind.DIFF)
    }
}
