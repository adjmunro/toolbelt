package nz.adjmunro.toolbelt.exceptions

import com.intellij.openapi.progress.ProgressManager
import com.intellij.psi.PsiElement
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.allOverriddenSymbols
import org.jetbrains.kotlin.analysis.api.symbols.symbol
import org.jetbrains.kotlin.psi.KtCallableReferenceExpression
import org.jetbrains.kotlin.psi.KtCatchClause
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassInitializer
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtEnumEntry
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.KtObjectLiteralExpression
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtPrimaryConstructor
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPropertyAccessor
import org.jetbrains.kotlin.psi.KtSecondaryConstructor
import org.jetbrains.kotlin.psi.KtSuperTypeList
import org.jetbrains.kotlin.psi.KtTryExpression
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject

/** An exception that nothing handles. */
internal class Unhandled(
    val exception: ExceptionType,
    /** Set when the throw is inside the private function called here. */
    val origin: Origin?,
    val way: WayOut,
)

/** `read()` in `header()`. [callee] is null for a `throw`. */
internal data class Origin(val callee: String?, val function: String)

/** How an unhandled exception got out, which decides the fixes on offer. */
internal class WayOut(
    /** Where `@Throws` would handle it. Several constructors when a class has no primary one. */
    val declareOn: List<KtDeclaration> = emptyList(),
    /** A `try` that already surrounds the code but has no matching `catch`. */
    val enclosingTry: KtTryExpression? = null,
    /** The first lambda on the way that may run later or elsewhere. */
    val lambda: LambdaArgument? = null,
)

/** Follows every exception in a file outwards until something handles it. */
internal class ExceptionFlow(private val file: KtFile, private val filter: ExceptionFilter, private val rules: LambdaRules) {
    private sealed interface Outcome
    private data object Handled : Outcome
    private class LeavesFunction(val function: KtDeclaration) : Outcome
    private class Escapes(val way: WayOut) : Outcome

    /** [caughtBy] caught it for certain, so `throw e` there throws it again. */
    private class Walk(val outcome: Outcome, val caughtBy: KtCatchClause?)

    private val walks = HashMap<ThrowSite, HashMap<ExceptionType, Walk>>()
    private val inferred = HashMap<KtDeclaration, LinkedHashMap<ExceptionType, Origin>>()
    private val caught = HashMap<KtCatchClause, LinkedHashSet<ExceptionType>>()
    private val runs = HashMap<KtExpression, LambdaRun>()
    private val handledBy = HashMap<KtDeclaration, List<ExceptionType>>()

    /** How often [findUnhandled] went over the file. */
    var passes = 0
        private set

    context(_: KaSession)
    fun findUnhandled(): Map<ThrowSite, List<Unhandled>> {
        val sites = collectThrowSites(file, filter)
        // A private function's exceptions depend on those of the functions it calls, in any order and
        // possibly in a circle. The sets only grow, so repeat until they stop.
        do {
            ProgressManager.checkCanceled()
            passes++
        } while (sites.count { site -> spread(site) } > 0)
        return sites.associateWith { site ->
            thrownAt(site).mapNotNull { (exception, origin) ->
                (walk(site, exception).outcome as? Escapes)?.let { Unhandled(exception, origin, it.way) }
            }
        }.filterValues { it.isNotEmpty() }
    }

    /** True if something new turned up. Visits every exception, so one pass spreads as far as it can. */
    context(_: KaSession)
    private fun spread(site: ThrowSite): Boolean {
        var grew = false
        for ((exception, origin) in thrownAt(site)) {
            val walk = walk(site, exception)
            if (walk.caughtBy != null && caught.getOrPut(walk.caughtBy, ::LinkedHashSet).add(exception)) grew = true
            val function = (walk.outcome as? LeavesFunction)?.function ?: continue
            val known = inferred.getOrPut(function, ::LinkedHashMap)
            if (exception !in known) {
                known[exception] = origin ?: Origin(site.callee, function.label())
                grew = true
            }
        }
        return grew
    }

    context(_: KaSession)
    private fun thrownAt(site: ThrowSite): Map<ExceptionType, Origin?> {
        val result = LinkedHashMap<ExceptionType, Origin?>()
        site.exceptions.forEach { result[it] = null }
        site.inferFrom.forEach { function -> inferred[function]?.forEach { (exception, origin) -> result.putIfAbsent(exception, origin) } }
        site.rethrown?.let { rethrown ->
            for (exception in caught[rethrown.clause].orEmpty()) {
                val type = rethrown.type
                val left = when {
                    type == null || exception.isSubtypeOf(type) -> exception
                    type.isSubtypeOf(exception) && filter.reports(type, declared = false) -> type
                    else -> continue
                }
                if (rethrown.check.answer(left) != false) result.putIfAbsent(left, null)
            }
        }
        return result
    }

    context(_: KaSession)
    private fun walk(site: ThrowSite, exception: ExceptionType): Walk =
        walks.getOrPut(site, ::HashMap).getOrPut(exception) { follow(site, exception) }

    context(_: KaSession)
    private fun follow(site: ThrowSite, exception: ExceptionType): Walk {
        var enclosingTry: KtTryExpression? = null
        var doubtful: LambdaArgument? = null
        var isDoubtful = false
        var default: KtParameter? = null

        fun escape(declareOn: List<KtDeclaration> = emptyList()) =
            Walk(Escapes(WayOut(if (isDoubtful) emptyList() else declareOn, enclosingTry, doubtful)), null)

        val property = site.element as? KtProperty
        if (property != null && !property.isLocal) {
            // The delegate throws when somebody reads or writes the property.
            return when {
                handles(property, exception) -> Walk(Handled, null)
                property.isInferred() -> Walk(LeavesFunction(property), null)
                else -> escape()
            }
        }
        var child: PsiElement = site.element
        // A reference stands for a lambda around the call, so start by leaving that.
        var node: PsiElement = if (site.isReference) child else child.parent
        while (true) {
            var next = node
            when (node) {
                is KtTryExpression -> if (child == node.tryBlock) {
                    val clause = node.catchClauses.firstOrNull { clause ->
                        clause.caughtException()?.let { exception.isSubtypeOf(it) } == true
                    }
                    if (clause != null) return Walk(Handled, clause.takeUnless { isDoubtful })
                    if (!isDoubtful && enclosingTry == null) enclosingTry = node
                }
                is KtLambdaExpression, is KtCallableReferenceExpression, is KtNamedFunction, is KtPropertyAccessor -> {
                    if (node is KtDeclaration && !(node is KtNamedFunction && node.isAnonymousFunction)) {
                        if (handles(node, exception)) return Walk(Handled, null)
                        // A default value only runs when the caller leaves the argument out.
                        if (node.isInferred()) return if (isDoubtful) escape() else Walk(LeavesFunction(default ?: node), null)
                        return escape(listOfNotNull(node.takeIf { it.canDeclareThrows() }))
                    }
                    val variable = (node as KtExpression).localFunction()
                    if (variable != null) return if (isDoubtful) escape() else Walk(LeavesFunction(variable), null)
                    if (node is KtCallableReferenceExpression && node != site.element) {
                        // The receiver of `io()::read` runs right here.
                    } else when (val run = leave(node, exception)) {
                        LambdaRun.InPlace -> {}
                        LambdaRun.Silent, is LambdaRun.Catches -> return Walk(Handled, null)
                        LambdaRun.Detached -> {
                            if (!isDoubtful) doubtful = rules.argument(node)
                            isDoubtful = true
                            return escape()
                        }
                        is LambdaRun.JoinsScope -> next = run.scope
                        LambdaRun.Unknown, is LambdaRun.Declares -> {
                            if (run is LambdaRun.Declares && run.types.any { exception.isSubtypeOf(it) }) return Walk(Handled, null)
                            if (!isDoubtful) doubtful = rules.argument(node)
                            isDoubtful = true
                        }
                    }
                }
                is KtParameter -> if (child == node.defaultValue) default = node
                is KtSecondaryConstructor, is KtPrimaryConstructor -> {
                    node as KtDeclaration
                    return if (handles(node, exception)) Walk(Handled, null) else escape(listOf(node))
                }
                is KtProperty -> if (!node.isLocal) {
                    val owner = node.containingClassOrObject ?: return escape()
                    val literal = owner.asLiteral()
                    if (literal != null) next = literal else return initialiser(owner, exception, ::escape)
                }
                is KtClassInitializer, is KtSuperTypeList -> {
                    val owner = node.parentClass() ?: return escape()
                    val literal = owner.asLiteral()
                    if (literal != null) next = literal else return initialiser(owner, exception, ::escape)
                }
                is KtFile -> return escape()
            }
            if (next !== node && next is KtLambdaExpression) {
                // Leave through the scope's lambda. A try between the two doesn't catch anything.
                child = next
                node = next
                continue
            }
            child = next
            node = next.parent ?: return escape()
        }
    }

    /** [LambdaRun.Catches] only if it catches this [exception]. */
    context(_: KaSession)
    private fun leave(lambda: KtExpression, exception: ExceptionType): LambdaRun {
        val run = runs.getOrPut(lambda) { rules.classify(lambda) }
        if (run !is LambdaRun.Catches) return run
        return if (run.calls.all { classes -> classes.any { it.covers(exception) } }) run else run.afterwards
    }

    context(_: KaSession)
    private fun initialiser(owner: KtClassOrObject, exception: ExceptionType, escape: (List<KtDeclaration>) -> Walk): Walk {
        if (owner !is KtClass || owner is KtEnumEntry) return escape(emptyList())
        val primary = owner.primaryConstructor
        val constructors = if (primary != null) listOf(primary) else owner.secondaryConstructors.filterNot { it.getDelegationCall().isCallToThis }
        if (constructors.isEmpty()) return escape(listOf(owner))
        return if (constructors.all { handles(it, exception) }) Walk(Handled, null) else escape(constructors)
    }

    context(_: KaSession)
    private fun handles(declaration: KtDeclaration, exception: ExceptionType): Boolean =
        handledBy.getOrPut(declaration) { declaredAnywhere(declaration) }.any { exception.isSubtypeOf(it) }

    /** An override may throw what the method it overrides declares. */
    context(_: KaSession)
    private fun declaredAnywhere(declaration: KtDeclaration): List<ExceptionType> {
        val symbols: List<KaCallableSymbol> = when (declaration) {
            is KtPropertyAccessor -> declaration.property.withOverridden(declaration.isSetter)
            is KtProperty -> declaration.withOverridden(setter = false) + declaration.withOverridden(setter = true)
            else -> (declaration.symbol as? KaCallableSymbol)?.let { listOf(it) + it.allOverriddenSymbols }.orEmpty()
        }
        return symbols.flatMap { declaredExceptions(it, declaration) }.distinct()
    }

    context(_: KaSession)
    private fun KtProperty.withOverridden(setter: Boolean): List<KaCallableSymbol> {
        val property = symbol as? KaPropertySymbol ?: return emptyList()
        return (listOf(property) + property.allOverriddenSymbols.filterIsInstance<KaPropertySymbol>())
            .mapNotNull { if (setter) it.setter else it.getter }
    }

    context(_: KaSession)
    private fun KtDeclaration.canDeclareThrows(): Boolean {
        val symbols = listOfNotNull(symbol, (this as? KtPropertyAccessor)?.property?.symbol)
        // Callers go through the base type and would never see it. Kotlin/Native doesn't compile it.
        if (symbols.any { it is KaCallableSymbol && it.allOverriddenSymbols.any() }) return false
        return symbols.none { it.isComposable() }
    }

    private fun KtDeclaration.label(): String = when (this) {
        is KtPropertyAccessor -> property.name.orEmpty()
        is KtNamedFunction -> "$name()"
        is KtParameter -> "${ownerFunction?.name}()"
        is KtProperty -> if (isLocal) "$name()" else name.orEmpty()
        else -> name.orEmpty()
    }

    private fun PsiElement.parentClass(): KtClassOrObject? = generateSequence(this) { it.parent }.firstNotNullOfOrNull { it as? KtClassOrObject }

    /** `object : Reader(io()) { }` runs its initialisers on the spot. */
    private fun KtClassOrObject.asLiteral(): KtObjectLiteralExpression? = (this as? KtObjectDeclaration)?.parent as? KtObjectLiteralExpression
}
