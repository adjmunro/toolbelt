package nz.adjmunro.toolbelt.catalogs

import com.intellij.codeInsight.hints.declarative.HintFormat
import com.intellij.codeInsight.hints.declarative.InlayActionData
import com.intellij.codeInsight.hints.declarative.InlayHintsCollector
import com.intellij.codeInsight.hints.declarative.InlayHintsProvider
import com.intellij.codeInsight.hints.declarative.InlayTreeSink
import com.intellij.codeInsight.hints.declarative.InlineInlayPosition
import com.intellij.codeInsight.hints.declarative.PresentationTreeBuilder
import com.intellij.codeInsight.hints.declarative.PsiPointerInlayActionNavigationHandler
import com.intellij.codeInsight.hints.declarative.PsiPointerInlayActionPayload
import com.intellij.codeInsight.hints.declarative.SharedBypassCollector
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.util.text.StringUtil
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.createSmartPointer
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.GrReferenceExpression
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.path.GrMethodCallExpression
import java.util.Optional

/** The platform cuts each piece of hint text at 30 characters, which would lose the version. So hand it over in pieces. */
internal fun PresentationTreeBuilder.linkedText(text: String, action: InlayActionData) =
    clickHandlerScope(action) { text.chunked(30).forEach { text(it) } }

/** A dotted chain of plain names in a script, such as `libs.foo.bar`, and where a hint for it goes. */
internal class Chain(val names: List<String>, val hintOffset: Int)

/** `libs.foo.bar` in Kotlin scripts. */
internal class KotlinScriptHints : ScriptHints(".gradle.kts") {
    override fun chainAt(element: PsiElement): Chain? {
        if (element !is KtDotQualifiedExpression) return null
        val names = names(element) ?: return null
        val parent = element.parent as? KtDotQualifiedExpression
        if (parent == null || parent.receiverExpression != element) return Chain(names, element.textRange.endOffset)
        return when (val next = parent.selectorExpression) {
            // Part of a longer chain, which gets the hint.
            is KtNameReferenceExpression -> null
            is KtCallExpression -> {
                val unwraps = next.calleeExpression?.text in UNWRAP_CALLS
                Chain(names, (if (unwraps) parent else element).textRange.endOffset)
            }
            else -> Chain(names, element.textRange.endOffset)
        }
    }

    private fun names(expression: KtDotQualifiedExpression): List<String>? {
        val names = ArrayDeque<String>()
        var current: KtExpression = expression
        while (current is KtDotQualifiedExpression) {
            names.addFirst((current.selectorExpression as? KtNameReferenceExpression)?.getReferencedName() ?: return null)
            current = current.receiverExpression
        }
        names.addFirst((current as? KtNameReferenceExpression)?.getReferencedName() ?: return null)
        return names
    }
}

/** `libs.foo.bar` in Groovy scripts. */
internal class GroovyScriptHints : ScriptHints(".gradle") {
    override fun chainAt(element: PsiElement): Chain? {
        if (element !is GrReferenceExpression || element.parent is GrReferenceExpression) return null
        val names = names(element) ?: return null
        val call = (element.parent as? GrMethodCallExpression)?.takeIf { it.invokedExpression == element }
            ?: return Chain(names, element.textRange.endOffset)
        // The last name is the method.
        val receiver = element.qualifierExpression ?: return null
        val end = if (names.last() in UNWRAP_CALLS) call else receiver
        return Chain(names.dropLast(1), end.textRange.endOffset)
    }

    private fun names(expression: GrReferenceExpression): List<String>? {
        val names = ArrayDeque<String>()
        var current: PsiElement? = expression
        while (current is GrReferenceExpression) {
            names.addFirst(current.referenceName ?: return null)
            current = current.qualifierExpression ?: return names
        }
        return null
    }
}

/** Shows what a catalogue accessor stands for, right after the accessor. */
internal abstract class ScriptHints(private val scriptSuffix: String) : InlayHintsProvider, DumbAware {
    /** The chain that ends at [element], or null if there is none or it is part of a longer one. */
    protected abstract fun chainAt(element: PsiElement): Chain?

    override fun createCollector(file: PsiFile, editor: Editor): InlayHintsCollector? {
        if (!CatalogsSettings.isOn { it.scriptHints } || !file.name.endsWith(scriptSuffix)) return null
        return object : SharedBypassCollector {
            private val catalogs = HashMap<String, Optional<Catalog>>()

            override fun collectFromElement(element: PsiElement, sink: InlayTreeSink) {
                val chain = chainAt(element) ?: return
                if (chain.names.size < 2) return
                val name = chain.names.first()
                // Most names are no catalogue, and that is worth remembering too.
                val catalog = catalogs.getOrPut(name) { Optional.ofNullable(CatalogFiles.find(file, name)?.let(Catalog::of)) }
                    .orElse(null) ?: return
                val entry = find(catalog, chain.names.drop(1)) ?: return
                show(catalog, entry, chain.hintOffset, sink)
            }
        }
    }

    private fun find(catalog: Catalog, names: List<String>): Entry? =
        catalog.find(names.joinToString("."))
            // libs.foo.orNull, where foo is the entry.
            ?: names.takeIf { it.size > 1 && it.last() in PROVIDER_PROPERTIES }
                ?.let { catalog.find(it.dropLast(1).joinToString(".")) }

    private fun show(catalog: Catalog, entry: Entry, offset: Int, sink: InlayTreeSink) {
        val open = InlayActionData(
            PsiPointerInlayActionPayload(entry.key.createSmartPointer()),
            PsiPointerInlayActionNavigationHandler.HANDLER_ID,
        )
        sink.addPresentation(
            InlineInlayPosition(offset, relatedToPrevious = true),
            tooltip = tooltip(catalog, entry),
            hintFormat = HintFormat.default,
        ) { linkedText(label(entry), open) }
    }

    private fun label(entry: Entry): String = when (entry) {
        is VersionEntry -> entry.version.toString()
        is Dependency -> entry.notationWithVersion()
        is BundleEntry -> StringUtil.pluralize("library", entry.members.size).let { "${entry.members.size} $it" }
    }

    private fun tooltip(catalog: Catalog, entry: Entry): String? = when (entry) {
        is VersionEntry -> null
        is Dependency -> when {
            entry.brokenRef -> "The catalogue has no version named ${entry.versionRef}"
            entry.version == null -> "No version in the catalogue. A BOM or another constraint has to set it."
            else -> null
        }
        is BundleEntry -> entry.members.joinToString("<br>", "<html>", "</html>") {
            StringUtil.escapeXmlEntities(catalog.library(it)?.notationWithVersion() ?: "$it (not in the catalogue)")
        }
    }

    protected companion object {
        /** Calls that give the entry itself, so the hint reads better after them. */
        val UNWRAP_CALLS = setOf("get", "asProvider")
        private val PROVIDER_PROPERTIES = setOf("orNull", "isPresent", "present")
    }
}
