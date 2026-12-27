package nz.adjmunro.toolbelt.verticalmap

import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.GeneratedSourcesFilter
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.psi.PsiManager
import com.intellij.psi.SmartPointerManager
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtTypeReference
import org.jetbrains.kotlin.psi.KtUserType
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject

/**
 * The functions and properties that say they give or take the data class behind [code]. A map can't start from the class, as
 * it is on many paths, so it has to be one of these. Null if it is no data class.
 */
internal suspend fun usersOf(project: Project, code: CodePointer): List<CodeLink>? {
    val name = smartReadAction(project) { (code.element as? KtClass)?.takeIf(::isDataClass)?.name } ?: return null
    val files = smartReadAction(project) { filesWithWord(project, name) }.sortedBy { it.path }
    return files.flatMap { file ->
        smartReadAction(project) {
            if (!file.isValid || ProjectFileIndex.getInstance(project).isInTestSourceContent(file) || GeneratedSourcesFilter.isGeneratedSourceByAnyFilter(file, project)) return@smartReadAction emptyList()
            (PsiManager.getInstance(project).findFile(file) as? KtFile)?.collectDescendantsOfType<KtCallableDeclaration> { it.isUser(name) }.orEmpty()
                .map { CodeLink(listOfNotNull(it.containingClassOrObject?.name, it.name).joinToString("."), SmartPointerManager.createPointer(it)) }
        }
    }
}

private fun isDataClass(type: KtClass) = type.isData() || type.annotationEntries.any { it.shortName?.asString() in DATA_ANNOTATIONS }

/** By its name as it is written there. One that only turns it into something else is on no path of its own. */
private fun KtCallableDeclaration.isUser(name: String): Boolean {
    if (this is KtParameter || this is KtProperty && isLocal || this is KtNamedFunction && isLocal || receiverTypeReference != null || containingClassOrObject?.name == name) return false
    return (listOf(typeReference) + valueParameters.map { it.typeReference }).any { it?.names(name) == true }
}

private fun KtTypeReference.names(name: String) = collectDescendantsOfType<KtUserType>().any { it.referencedName == name }

private val DATA_ANNOTATIONS = setOf("Entity", "Serializable", "JsonClass")
