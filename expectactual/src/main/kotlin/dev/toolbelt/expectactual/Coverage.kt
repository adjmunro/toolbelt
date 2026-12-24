package dev.toolbelt.expectactual

import com.intellij.openapi.module.ModuleUtilCore
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectRootModificationTracker
import com.intellij.psi.SmartPsiElementPointer
import com.intellij.psi.createSmartPointer
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import com.intellij.psi.util.PsiModificationTracker
import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.idea.facet.KotlinFacetModificationTracker
import org.jetbrains.kotlin.idea.stubindex.KotlinFullClassNameIndex
import org.jetbrains.kotlin.idea.stubindex.KotlinTopLevelFunctionFqnNameIndex
import org.jetbrains.kotlin.idea.stubindex.KotlinTopLevelPropertyFqnNameIndex
import org.jetbrains.kotlin.idea.stubindex.KotlinTopLevelTypeAliasFqNameIndex
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtConstructor
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtEnumEntry
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtTypeAlias

/** What one target has for one `expect`. */
sealed interface Cell {
    /** [sourceSet] is where the actual is, which may be above the target. */
    data class Present(val sourceSet: String, val actual: SmartPsiElementPointer<KtDeclaration>) : Cell

    /** The actual class is there but lacks [members]. */
    data class Incomplete(
        val sourceSet: String,
        val actual: SmartPsiElementPointer<KtDeclaration>,
        val members: List<KtDeclaration>,
    ) : Cell

    data object Missing : Cell

    /** No actual, and none needed: the declaration is an `@OptionalExpectation`. */
    data object Optional : Cell
}

/** [cells] has one entry per target below the declaration's source set, in the project's module order. */
class Coverage(val declaration: KtNamedDeclaration, val sourceSet: SourceSet, val cells: Map<SourceSet, Cell>) {
    val missing: List<SourceSet> get() = cells.filterValues { it == Cell.Missing }.keys.sortedBy { it.targetName }
}

internal fun KtDeclaration.isExpect(): Boolean = hasModifier(KtTokens.EXPECT_KEYWORD)
internal fun KtDeclaration.isActual(): Boolean = hasModifier(KtTokens.ACTUAL_KEYWORD)

/** Needs a read action in smart mode, off the EDT. The gutter and the inspection share the result. */
internal fun coverageOf(file: KtFile): List<Coverage> = CachedValuesManager.getCachedValue(file) {
    val project = file.project
    CachedValueProvider.Result.create(
        computeCoverage(file),
        PsiModificationTracker.MODIFICATION_COUNT,
        ProjectRootModificationTracker.getInstance(project),
        KotlinFacetModificationTracker.getInstance(project),
    )
}

private fun computeCoverage(file: KtFile): List<Coverage> {
    val graph = SourceSetGraph.get(file.project)
    if (graph.isEmpty) return emptyList()
    val expects = file.declarations.filterIsInstance<KtNamedDeclaration>().filter { it.isExpect() }
    if (expects.isEmpty()) return emptyList()
    val sourceSet = graph[ModuleUtilCore.findModuleForFile(file.originalFile)] ?: return emptyList()
    val scope = scopeOf(file.project, sourceSet.actualSourceSets)
    return expects.map { coverageOf(it, sourceSet, graph, scope) }
}

private fun coverageOf(expect: KtNamedDeclaration, sourceSet: SourceSet, graph: SourceSetGraph, scope: GlobalSearchScope): Coverage {
    val actuals = actualCandidates(expect, scope)
        .groupBy { graph[ModuleUtilCore.findModuleForPsiElement(it)] }
        .mapValues { (_, candidates) -> candidates.firstOrNull { it.actualises(expect) } }
    val withoutActual = if (expect.annotationEntries.any { it.shortName?.asString() == "OptionalExpectation" }) Cell.Optional else Cell.Missing
    val found = HashMap<SourceSet, Cell>()
    val cells = sourceSet.targets.associateWith { target ->
        val provider = target.providersFor(sourceSet).firstOrNull { actuals[it] != null }
        if (provider == null) withoutActual else found.getOrPut(provider) { cellFor(expect, provider, actuals.getValue(provider)!!) }
    }
    return Coverage(expect, sourceSet, cells)
}

private fun cellFor(expect: KtNamedDeclaration, sourceSet: SourceSet, actual: KtNamedDeclaration): Cell {
    val members = if (expect is KtClassOrObject && actual is KtClassOrObject) missingMembers(expect, actual) else emptyList()
    val pointer = (actual as KtDeclaration).createSmartPointer()
    return if (members.isEmpty()) Cell.Present(sourceSet.name, pointer) else Cell.Incomplete(sourceSet.name, pointer, members)
}

/** Declarations marked `actual` with the same full name. Reads the stub index only. */
internal fun actualCandidates(expect: KtNamedDeclaration, scope: GlobalSearchScope): List<KtNamedDeclaration> {
    val name = expect.fqName?.asString() ?: return emptyList()
    val project: Project = expect.project
    val named: Collection<KtNamedDeclaration> = when (expect) {
        is KtNamedFunction -> KotlinTopLevelFunctionFqnNameIndex[name, project, scope]
        is KtProperty -> KotlinTopLevelPropertyFqnNameIndex[name, project, scope]
        is KtClassOrObject -> KotlinFullClassNameIndex[name, project, scope] + KotlinTopLevelTypeAliasFqNameIndex[name, project, scope]
        else -> emptyList()
    }
    return named.filter { it.isActual() }
}

/** Asks the compiler's own matcher, so overloads, receivers and generics are told apart. */
@OptIn(KaExperimentalApi::class)
private fun KtDeclaration.actualises(expect: KtDeclaration): Boolean = analyze(this) { matches(this@actualises, expect) }

@OptIn(KaExperimentalApi::class)
private fun KaSession.matches(actual: KtDeclaration, expect: KtDeclaration): Boolean =
    actual.symbol.getExpectsForActual().any { it.psi == expect }

/** Members written in [expect] that [actual] has no counterpart for. */
private fun missingMembers(expect: KtClassOrObject, actual: KtClassOrObject): List<KtDeclaration> {
    val members = listOfNotNull(expect.primaryConstructor) + expect.declarations
    if (members.isEmpty()) return emptyList()
    return analyze(actual) {
        members.flatMap { member ->
            when (member) {
                is KtTypeAlias -> emptyList()
                is KtConstructor<*> -> if (hasConstructor(actual, member)) emptyList() else listOf(member)
                is KtEnumEntry ->
                    if (actual.declarations.any { it is KtEnumEntry && it.name == member.name }) emptyList() else listOf(member)
                is KtClassOrObject -> {
                    val nested = actual.declarations.firstOrNull { it is KtNamedDeclaration && it.name == member.name && it.isActual() }
                    when (nested) {
                        null -> listOf(member)
                        is KtClassOrObject -> missingMembers(member, nested)
                        else -> emptyList()
                    }
                }
                is KtNamedFunction, is KtProperty -> if (hasMember(actual, member as KtNamedDeclaration)) emptyList() else listOf(member)
                else -> emptyList()
            }
        }
    }
}

private fun KaSession.hasConstructor(actual: KtClassOrObject, expect: KtConstructor<*>): Boolean {
    val constructors = (listOfNotNull(actual.primaryConstructor) + actual.secondaryConstructors)
    // A class with no constructor written down still has the empty one.
    if (constructors.isEmpty()) return expect.valueParameters.isEmpty()
    return constructors.any { matches(it, expect) }
}

@OptIn(KaExperimentalApi::class)
private fun KaSession.hasMember(actual: KtClassOrObject, expect: KtNamedDeclaration): Boolean {
    val name = expect.nameAsName ?: return true
    val declared = actual.declarations.filter { it is KtNamedDeclaration && it.name == expect.name && it.isActual() }
    if (declared.any { matches(it, expect) }) return true
    if (expect is KtProperty && actual.primaryConstructorParameters.any { it.hasValOrVar() && it.name == expect.name && it.isActual() }) return true
    // The actual class may inherit the member instead. Only then is there nothing of that name to compare.
    val symbol = actual.symbol as? KaClassSymbol ?: return true
    return symbol.memberScope.callables(name).any { it.containingDeclaration != symbol }
}
