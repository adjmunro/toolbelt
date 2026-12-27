package nz.adjmunro.toolbelt.verticalmap

import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiManager
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.PsiSearchHelper
import com.intellij.psi.search.UsageSearchContext
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtReturnExpression
import org.jetbrains.kotlin.psi.KtTypeReference
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject

/** One data class is turned into another, as `fun BookEntity.toBook(): Book` does. By their qualified names. */
internal data class Conversion(val from: String, val to: String)

/**
 * Which data classes on [map] are made from each other. It goes by functions that are called on one of them and return the
 * other, as they are written. A class that only holds another isn't made from it.
 */
internal suspend fun conversionsOn(project: Project, map: VerticalMap): Set<Conversion> {
    val names = map.data.groupBy({ it.name.substringAfterLast('.') }, { it.name })
    if (names.size < 2) return emptySet()
    val files = smartReadAction(project) { names.keys.associateWith { filesWithWord(project, it) } }
    val times = files.values.flatten().groupingBy { it }.eachCount()
    // Both names have to be there. A class that is used everywhere isn't worth reading everything for.
    val worthReading = times.filterValues { it > 1 }.keys.sortedBy { it.path }.take(MOST_FILES)
    return worthReading.flatMapTo(LinkedHashSet()) { file ->
        smartReadAction(project) {
            (file.takeIf { it.isValid }?.let(PsiManager.getInstance(project)::findFile) as? KtFile)?.collectDescendantsOfType<KtNamedFunction>().orEmpty().flatMap { function ->
                val from = function.receiverTypeReference?.shortName() ?: function.containingClassOrObject?.name
                val to = function.typeReference?.shortName() ?: function.made()
                if (from == to) emptyList() else names[from].orEmpty().flatMap { one -> names[to].orEmpty().map { Conversion(one, it) } }
            }
        }
    }
}

private const val MOST_FILES = 60

internal fun filesWithWord(project: Project, word: String): List<VirtualFile> = buildList {
    PsiSearchHelper.getInstance(project).processCandidateFilesForText(GlobalSearchScope.projectScope(project), UsageSearchContext.IN_CODE, true, word) { file ->
        if (file.extension == "kt") add(file)
        size < 10 * MOST_FILES
    }
}

/** `Book` for `app.data.Book?`. Not for `List<Book>`, as one row of a table isn't made from another. */
private fun KtTypeReference.shortName(): String? = text.removeSuffix("?").takeIf { '<' !in it && '(' !in it }?.substringAfterLast('.')

/** What `fun BookEntity.toBook() = Book(title)` gives, without a type of its own. */
private fun KtNamedFunction.made(): String? {
    val given = if (hasBlockBody()) (bodyBlockExpression?.statements?.lastOrNull() as? KtReturnExpression)?.returnedExpression else bodyExpression
    return (given as? KtCallExpression)?.calleeExpression?.text
}
