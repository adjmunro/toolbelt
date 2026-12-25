package nz.adjmunro.toolbelt.expectactual

import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiMethod
import com.intellij.psi.search.GlobalSearchScope
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.idea.stubindex.KotlinFullClassNameIndex
import org.jetbrains.kotlin.idea.stubindex.KotlinTopLevelTypeAliasFqNameIndex
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtConstructor
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtImportDirective
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtSimpleNameExpression
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject
import org.jetbrains.kotlin.psi.psiUtil.getParentOfType
import org.jetbrains.kotlin.resolve.ImportPath

/**
 * What short names already mean where a stub goes. Needs a read action in smart mode, off the EDT.
 *
 * [file] is null for a new file. [planned] are the imports that earlier stubs bring to the same file.
 */
internal class TargetNames(
    private val module: Module,
    private val packageName: FqName,
    val file: KtFile?,
    private val planned: List<ImportPath> = emptyList(),
) {
    private val project: Project = module.project
    private val imports = file?.importDirectives.orEmpty().mapNotNull { it.importPath } + planned
    private val scope = GlobalSearchScope.moduleWithDependenciesAndLibrariesScope(module)

    /** True if [short] can't stand for [name] in a stub. [imported] says that the stub would import it. */
    fun isTaken(short: String, name: FqName, imported: Boolean): Boolean {
        val explicit = imports.filter { !it.isAllUnder && it.importedName?.asString() == short }
        if (explicit.isNotEmpty()) return explicit.none { it.fqName == name }
        // An import of our own beats everything else, but must not change what the file's own code means.
        if (imported) return usedForSomethingElse(short, name)
        if (name.isRoot || name.parent() == packageName) return false
        // No import, so it comes from Kotlin's default ones. The package and star imports come before those.
        val places = listOf(packageName) + imports.filter { it.isAllUnder }.map { it.fqName }
        return places.any { it != name.parent() && classExists(it.child(Name.identifier(short))) }
    }

    private fun usedForSomethingElse(short: String, name: FqName): Boolean =
        file?.collectDescendantsOfType<KtSimpleNameExpression> { it.getReferencedName() == short }.orEmpty().any { reference ->
            reference.getParentOfType<KtImportDirective>(strict = true) == null &&
                reference.mainReference.resolve()?.let(::fqNameOf).let { it != null && it != name && it.shortName().asString() == short }
        }

    private fun classExists(name: FqName): Boolean =
        JavaPsiFacade.getInstance(project).findClass(name.asString(), scope) != null ||
            KotlinFullClassNameIndex[name.asString(), project, scope].isNotEmpty() ||
            KotlinTopLevelTypeAliasFqNameIndex[name.asString(), project, scope].isNotEmpty()
}

internal fun fqNameOf(element: PsiElement): FqName? = when (element) {
    is KtConstructor<*> -> element.containingClassOrObject?.fqName
    is KtNamedDeclaration -> element.fqName
    is PsiClass -> element.qualifiedName?.let(::FqName)
    is PsiMethod -> if (element.isConstructor) element.containingClass?.let(::fqNameOf) else null
    else -> null
}
