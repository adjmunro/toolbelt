package nz.adjmunro.toolbelt.expectactual

import com.intellij.openapi.application.ReadConstraint
import com.intellij.openapi.application.constrainedReadAction
import com.intellij.openapi.module.ModuleUtilCore
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiManager
import com.intellij.psi.impl.cache.CacheManager
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.UsageSearchContext
import org.jetbrains.kotlin.idea.KotlinFileType
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedDeclaration

/** Finds `expect` declarations through the word index and stubs, so only files that have one are parsed. */
internal open class ExpectScanner(private val project: Project) {
    /** Every row in [files], in short cancellable read actions, one file each. */
    suspend fun rows(files: Collection<VirtualFile>, onFile: suspend () -> Unit = {}): Map<VirtualFile, List<ExpectRow>> {
        val rows = LinkedHashMap<VirtualFile, List<ExpectRow>>()
        for (file in files) {
            rows[file] = read { if (concerns(file)) ktFile(file)?.let(::rowsOf).orEmpty() else emptyList() }
            onFile()
        }
        return rows
    }

    open suspend fun filesWithExpects(): List<VirtualFile> = read {
        val sourceSets = SourceSetGraph.get(project).sourceSets.filter { it.targets.isNotEmpty() && isIncluded(it) }
        filesWithWord(project, "expect", scopeOf(project, sourceSets)).filter { file ->
            ktFile(file)?.declarations.orEmpty().any { it.isExpect() }
        }
    }

    /** Full names of the top-level expect and actual declarations in [file]. */
    suspend fun names(file: VirtualFile): Set<String> = read {
        ktFile(file)?.declarations.orEmpty()
            .filter { it.isExpect() || it.isActual() }
            .mapNotNullTo(HashSet()) { (it as? KtNamedDeclaration)?.fqName?.asString() }
    }

    suspend fun graph(): SourceSetGraph = read { SourceSetGraph.get(project) }

    private fun concerns(file: VirtualFile): Boolean {
        if (!file.isValid) return false
        val sourceSet = SourceSetGraph.get(project)[ModuleUtilCore.findModuleForFile(file, project)] ?: return false
        return isIncluded(sourceSet)
    }

    private fun ktFile(file: VirtualFile): KtFile? =
        if (file.isValid) PsiManager.getInstance(project).findFile(file) as? KtFile else null

    private suspend fun <T> read(action: () -> T): T =
        constrainedReadAction(ReadConstraint.inSmartMode(project), ReadConstraint.withDocumentsCommitted(project)) { action() }
}

internal fun isIncluded(sourceSet: SourceSet): Boolean = !sourceSet.isTest || ExpectActualSettings.getInstance().testSourceSets

/** Kotlin files that use [word] in code. Reads the word index only. */
internal fun filesWithWord(project: Project, word: String, scope: GlobalSearchScope): List<VirtualFile> =
    CacheManager.getInstance(project)
        .getVirtualFilesWithWord(word, UsageSearchContext.IN_CODE, GlobalSearchScope.getScopeRestrictedByFileTypes(scope, KotlinFileType.INSTANCE), true)
        .sortedBy { it.path }
