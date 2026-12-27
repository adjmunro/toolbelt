package nz.adjmunro.toolbelt.verticalmap.library

import nz.adjmunro.toolbelt.verticalmap.Place
import nz.adjmunro.toolbelt.verticalmap.hasAnnotation
import nz.adjmunro.toolbelt.verticalmap.sourceClass
import nz.adjmunro.toolbelt.verticalmap.toPlace
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.components.resolveToCall
import org.jetbrains.kotlin.analysis.api.expressions.expressionType
import org.jetbrains.kotlin.analysis.api.resolution.successfulFunctionCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.symbols.KaConstructorSymbol
import org.jetbrains.kotlin.analysis.api.symbols.classSymbol
import org.jetbrains.kotlin.analysis.api.symbols.isSubClassOf
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtConstructor
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtReturnExpression
import org.jetbrains.kotlin.psi.KtTreeVisitorVoid
import org.jetbrains.kotlin.psi.KtWhenExpression

/** What the code of a definition returns. See [nz.adjmunro.toolbelt.verticalmap.Definition]. */
internal class Made(
    val makes: List<KtClassOrObject>, val wraps: List<KtClassOrObject>, val isMaker: Boolean, val passesOn: Boolean,
    private val asks: Map<Pair<KtClassOrObject, String>, Set<String>> = emptyMap(),
) {
    fun asks(): Map<Pair<Place, String>, Set<String>> = asks.mapKeys { (parameter, _) -> parameter.first.toPlace() to parameter.second }
}

/** [type] is what the definition says it provides, if it does. */
context(_: KaSession)
internal fun made(results: List<KtExpression>, type: KtClassOrObject?): Made {
    val makes = LinkedHashSet<KtClassOrObject>()
    val wraps = LinkedHashSet<KtClassOrObject>()
    var isMaker = false
    var passesOn = false
    val asks = HashMap<Pair<KtClassOrObject, String>, Set<String>>()
    for (result in results.flatMap { it.branches() }) {
        val made = result.expressionType?.sourceClass()
        val call = result.call()?.resolveToCall()?.successfulFunctionCallOrNull()
        if (made != null && (made != type || call?.symbol is KaConstructorSymbol)) {
            makes += made
        } else {
            passesOn = passesOn || result is KtNameReferenceExpression || call?.symbol?.callableId?.packageName?.asString()?.startsWith("org.koin") == true
        }
        if (call?.symbol is KaConstructorSymbol) {
            isMaker = true
            result.call()?.let {
                wraps += it.inner(type ?: made)
                it.findAsks(asks)
            }
        }
    }
    return Made(makes.toList(), wraps.toList(), isMaker, passesOn, asks)
}

/** Other implementations of [type] among what a constructor gets, from the outside in. */
context(_: KaSession)
private fun KtCallExpression.inner(type: KtClassOrObject?): List<KtClassOrObject> {
    val provided = type?.classSymbol ?: return emptyList()
    return valueArguments.mapNotNull { it.getArgumentExpression() }.flatMap { argument ->
        val passed = argument.expressionType?.sourceClass()?.takeIf { it != type && it.classSymbol?.isSubClassOf(provided) == true }
        listOfNotNull(passed) + argument.call()?.inner(type).orEmpty()
    }
}

/** What a constructor gets, and those of the objects it gets, if the code puts them together right here. */
context(_: KaSession)
private fun KtCallExpression.findAsks(found: MutableMap<Pair<KtClassOrObject, String>, Set<String>>) {
    val call = resolveToCall()?.successfulFunctionCallOrNull() ?: return
    val made = (call.symbol as? KaConstructorSymbol)?.returnType?.sourceClass() ?: return
    for ((argument, parameter) in call.valueArgumentMapping) {
        found[made to parameter.name.asString()] = argument.askedQualifiers()
        argument.call()?.findAsks(found)
    }
}

/** `named("local")` in `get(named("local"))`, or the annotations of a parameter or property. */
context(_: KaSession)
private fun KtExpression.askedQualifiers(): Set<String> {
    call()?.let { return setOfNotNull(it.koinQualifier()) }
    return ((this as? KtNameReferenceExpression)?.mainReference?.resolve() as? KtCallableDeclaration)?.askedQualifiers().orEmpty()
}

/** Whether DI puts something in here by itself. */
context(_: KaSession)
internal fun KtCallableDeclaration.isInjected(): Boolean {
    if (hasAnnotation("Inject")) return true
    if (this is KtProperty) return (delegateExpression ?: initializer)?.call()?.resolveToCall()?.successfulFunctionCallOrNull()?.symbol.let { it?.callableId?.packageName?.asString()?.startsWith("org.koin.") == true }
    return when (val function = (this as? KtParameter)?.ownerDeclaration) {
        is KtConstructor<*> -> function.hasAnnotation("Inject", "AssistedInject") || function.getContainingClassOrObject().hasAnnotation("Inject", "AssistedInject", "HiltViewModel")
        else -> function?.hasAnnotation("Binds", "Provides") == true
    }
}

/** Its annotations, or for `by inject(named("local"))` what that says. */
context(_: KaSession)
internal fun KtCallableDeclaration.askedQualifiers(): Set<String> {
    val value = (this as? KtProperty)?.let { it.delegateExpression ?: it.initializer }
    return qualifiers() + setOfNotNull(value?.call()?.koinQualifier())
}

private fun KtExpression.call(): KtCallExpression? = (if (this is KtQualifiedExpression) selectorExpression else this) as? KtCallExpression

/** What a function with this body returns. */
internal fun KtExpression.results(): List<KtExpression> {
    if (this !is KtBlockExpression) return listOf(this)
    val found = ArrayList<KtExpression>()
    accept(object : KtTreeVisitorVoid() {
        override fun visitReturnExpression(expression: KtReturnExpression) {
            expression.returnedExpression?.let(found::add)
        }

        // Its `return` may be its own.
        override fun visitLambdaExpression(expression: KtLambdaExpression) = Unit
        override fun visitNamedFunction(function: KtNamedFunction) = Unit
    })
    return found
}

/** Each value that this can have. */
private fun KtExpression.branches(): List<KtExpression> = when (this) {
    is KtParenthesizedExpression -> expression?.branches().orEmpty()
    is KtBlockExpression -> statements.lastOrNull()?.branches().orEmpty()
    is KtIfExpression -> listOfNotNull(then, `else`).flatMap { it.branches() }
    is KtWhenExpression -> entries.mapNotNull { it.expression }.flatMap { it.branches() }
    is KtBinaryExpression -> if (operationToken == KtTokens.ELVIS) listOfNotNull(left, right).flatMap { it.branches() } else listOf(this)
    // `Books().apply { … }` is still that object.
    is KtQualifiedExpression -> if (call()?.calleeExpression?.text in setOf("apply", "also")) receiverExpression.branches() else listOf(this)
    else -> listOf(this)
}
