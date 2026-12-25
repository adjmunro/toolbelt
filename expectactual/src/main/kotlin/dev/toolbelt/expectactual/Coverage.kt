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
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolOrigin
import org.jetbrains.kotlin.analysis.api.symbols.KaVariableSymbol
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.symbol
import org.jetbrains.kotlin.idea.facet.KotlinFacetModificationTracker
import org.jetbrains.kotlin.idea.stubindex.KotlinFullClassNameIndex
import org.jetbrains.kotlin.idea.stubindex.KotlinTopLevelFunctionFqnNameIndex
import org.jetbrains.kotlin.idea.stubindex.KotlinTopLevelPropertyFqnNameIndex
import org.jetbrains.kotlin.idea.stubindex.KotlinTopLevelTypeAliasFqNameIndex
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtConstructor
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtEnumEntry
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtLiteralStringTemplateEntry
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtTypeAlias
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType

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

    /** No actual, and none needed: an `@OptionalExpectation`, or the author suppressed the error. */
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
    val withoutActual = if (expect.needsNoActual()) Cell.Optional else Cell.Missing
    val found = HashMap<SourceSet, Cell>()
    val cells = sourceSet.targets.associateWith { target ->
        val provider = target.providersFor(sourceSet).firstOrNull { actuals[it] != null }
        if (provider == null) withoutActual else found.getOrPut(provider) { cellFor(expect, provider, actuals.getValue(provider)!!) }
    }
    return Coverage(expect, sourceSet, cells)
}

/** Room's guide asks for the suppression, because its compiler generates the actuals during the build. */
private fun KtNamedDeclaration.needsNoActual(): Boolean =
    annotationEntries.any { it.shortName?.asString() == "OptionalExpectation" } ||
        (annotationEntries + containingKtFile.annotationEntries).any { it.suppressesMissingActual() }

private fun KtAnnotationEntry.suppressesMissingActual(): Boolean =
    shortName?.asString() == "Suppress" && collectDescendantsOfType<KtLiteralStringTemplateEntry>().any { entry ->
        MISSING_ACTUAL_IDS.any { it.equals(entry.text, ignoreCase = true) }
    }

/** The IDE's inspection, and the compiler's error. */
private val MISSING_ACTUAL_IDS = listOf("KotlinNoActualForExpect", "NO_ACTUAL_FOR_EXPECT")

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
    // The actual class may inherit the member, delegate it, or get it generated. The compiler's matcher only takes
    // a declaration marked `actual`, so these are compared by hand. One written in the class itself needs `actual`.
    val symbol = actual.symbol as? KaClassSymbol ?: return true
    val written = actual.declarations.toSet() + actual.primaryConstructorParameters
    val expected = (expect as KtDeclaration).symbol as? KaCallableSymbol ?: return true
    return symbol.memberScope.callables(name).any { found ->
        val writtenHere = found.psi in written && found.origin != KaSymbolOrigin.SOURCE_MEMBER_GENERATED
        !writtenHere && mayStandFor(found, expected)
    }
}

/** False only if the signatures clearly differ. When in doubt it is no use to report a member as missing. */
private fun KaSession.mayStandFor(found: KaCallableSymbol, expected: KaCallableSymbol): Boolean {
    if ((found is KaFunctionSymbol) != (expected is KaFunctionSymbol)) return false
    if (expected is KaPropertySymbol && !expected.isVal && (found as? KaVariableSymbol)?.isVal == true) return false
    val foundReceiver = found.receiverParameter?.returnType
    val expectedReceiver = expected.receiverParameter?.returnType
    if ((foundReceiver == null) != (expectedReceiver == null)) return false
    if (foundReceiver != null && expectedReceiver != null && !mayBeSame(foundReceiver, expectedReceiver)) return false
    if (found !is KaFunctionSymbol || expected !is KaFunctionSymbol) return true
    return found.valueParameters.size == expected.valueParameters.size &&
        found.valueParameters.zip(expected.valueParameters).all { (a, b) -> mayBeSame(a.returnType, b.returnType) }
}

/** Compares plain classes only. A type parameter, a Java type or an expect class can turn out to be the other one. */
private fun KaSession.mayBeSame(found: KaType, expected: KaType): Boolean {
    val a = found.fullyExpandedType as? KaClassType ?: return true
    val b = expected.fullyExpandedType as? KaClassType ?: return true
    if (a.classId == b.classId) return a.isMarkedNullable == b.isMarkedNullable
    return (b.symbol as? KaClassSymbol)?.isExpect == true
}
