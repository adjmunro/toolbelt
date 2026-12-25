package nz.adjmunro.toolbelt.brackets

import com.intellij.codeHighlighting.TextEditorHighlightingPass
import com.intellij.codeHighlighting.TextEditorHighlightingPassFactory
import com.intellij.codeHighlighting.TextEditorHighlightingPassFactoryRegistrar
import com.intellij.codeHighlighting.TextEditorHighlightingPassRegistrar
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiFile

/**
 * Scans the whole file once per edit, off the EDT. An Annotator or a HighlightVisitor would be called for
 * each element, have to walk up the tree each time to learn its depth, and make a HighlightInfo per bracket.
 */
class BracketsPass(private val file: PsiFile, private val editor: Editor) :
    TextEditorHighlightingPass(file.project, editor.document, false), DumbAware {

    private val service = file.project.service<BracketsService>()

    override fun doCollectInformation(progress: ProgressIndicator) {
        service.update(file, editor)
    }

    override fun doApplyInformationToEditor() {
        service.updateScopes(editor.document)
    }
}

/** Dumb-aware, because the scan reads the syntax tree and resolves nothing. */
class BracketsPassFactory : TextEditorHighlightingPassFactory, TextEditorHighlightingPassFactoryRegistrar, DumbAware {
    override fun registerHighlightingPassFactory(registrar: TextEditorHighlightingPassRegistrar, project: Project) {
        // Waits for no other pass, so colours don't lag behind slow Kotlin analysis.
        registrar.registerTextEditorHighlightingPass(this, null, null, false, -1)
    }

    override fun createHighlightingPass(file: PsiFile, editor: Editor): TextEditorHighlightingPass? = when {
        !BracketsFeature.isEnabled -> null
        editor.editorKind == EditorKind.CONSOLE || editor.editorKind == EditorKind.PREVIEW -> null
        BracketGrammar.of(file) == null -> null
        else -> BracketsPass(file, editor)
    }
}
