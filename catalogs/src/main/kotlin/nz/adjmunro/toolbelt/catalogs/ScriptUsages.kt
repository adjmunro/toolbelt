package nz.adjmunro.toolbelt.catalogs

import com.intellij.openapi.application.QueryExecutorBase
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiReference
import com.intellij.psi.PsiReferenceBase
import com.intellij.psi.search.DelegatingGlobalSearchScope
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.RequestResultProcessor
import com.intellij.psi.search.UsageSearchContext
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.util.Processor
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.KtValueArgument
import org.toml.lang.psi.TomlKeySegment

/**
 * Uses of a catalogue entry in Kotlin scripts that Android Studio 2026.2 misses. It only looks at accessors that are a
 * whole argument, as in `implementation(libs.okio)`, and never at versions. So `libs.versions.minSdk` and `libs.okio.get()`
 * are left for this. From a script to the catalogue it needs no help. Adds to Find Usages, to Cmd-click on the entry and
 * to Rename.
 */
internal class ScriptUsages : QueryExecutorBase<PsiReference, ReferencesSearch.SearchParameters>(true) {
    override fun processQuery(parameters: ReferencesSearch.SearchParameters, consumer: Processor<in PsiReference>) {
        val key = parameters.elementToSearch as? TomlKeySegment ?: return
        if (!CatalogsFeature.isEnabled) return
        val entry = entryOf(key) ?: return
        val word = Accessors.accessor(entry.alias).substringAfterLast('.')
        val scope = parameters.effectiveSearchScope.let { if (it is GlobalSearchScope) KotlinScripts(it) else it }
        parameters.optimizer.searchWord(word, scope, UsageSearchContext.IN_CODE, true, key, Uses(key))
    }

    private class KotlinScripts(scope: GlobalSearchScope) : DelegatingGlobalSearchScope(scope) {
        override fun contains(file: VirtualFile) = file.name.endsWith(".gradle.kts") && super.contains(file)
    }

    private class Uses(private val key: TomlKeySegment) : RequestResultProcessor(key) {
        override fun processTextOccurrence(element: PsiElement, offset: Int, consumer: Processor<in PsiReference>): Boolean {
            val name = (element as? KtNameReferenceExpression ?: element.parent as? KtNameReferenceExpression) ?: return true
            val accessor = (name.parent as? KtDotQualifiedExpression)?.takeIf { it.selectorExpression == name } ?: return true
            return if (isUse(accessor)) consumer.process(AccessorReference(name, key)) else true
        }

        private fun isUse(accessor: KtDotQualifiedExpression): Boolean {
            val whole = generateSequence(accessor) { it.parent as? KtDotQualifiedExpression }
                .takeWhile { it == accessor || it.selectorExpression is KtNameReferenceExpression }.last()
            val names = plainNames(whole) ?: return false
            val entry = CatalogFiles.find(accessor.containingFile, names.first())
                ?.takeIf { it == key.containingFile }?.let { Catalog.of(it).find(names.drop(1)) } ?: return false
            if (entry.key != key || plainNames(accessor)?.size != entry.accessor.count { it == '.' } + 2) return false
            val isFoundAlready = entry !is VersionEntry && accessor.parent is KtValueArgument
            return !isFoundAlready
        }
    }

    private companion object {
        fun entryOf(key: TomlKeySegment): Entry? = CatalogFiles.asCatalog(key.containingFile)?.let(Catalog::of)?.entryOf(key)
    }
}

/** The last name of an accessor. The names before it can be part of the alias too, which matters when it gets another one. */
private class AccessorReference(name: KtNameReferenceExpression, private val key: TomlKeySegment) :
    PsiReferenceBase<KtNameReferenceExpression>(name, TextRange(0, name.textLength), true) {
    private val namesInAlias = key.name.orEmpty().let(Accessors::accessor).count { it == '.' } + 1

    override fun resolve(): PsiElement = key

    override fun handleElementRename(newElementName: String): PsiElement {
        val accessor = element.parent as KtDotQualifiedExpression
        val kept = plainNames(accessor)!!.dropLast(namesInAlias)
        val names = kept + Accessors.accessor(newElementName).split('.')
        return accessor.replace(KtPsiFactory(element.project).createExpression(Accessors.inKotlin(names)))
    }
}
