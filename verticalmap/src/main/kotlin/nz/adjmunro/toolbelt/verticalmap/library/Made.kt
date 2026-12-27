package nz.adjmunro.toolbelt.verticalmap.library

import nz.adjmunro.toolbelt.verticalmap.sourceClass
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.components.resolveToCall
import org.jetbrains.kotlin.analysis.api.expressions.expressionType
import org.jetbrains.kotlin.analysis.api.resolution.successfulFunctionCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.symbols.KaConstructorSymbol
import org.jetbrains.kotlin.analysis.api.symbols.classSymbol
import org.jetbrains.kotlin.analysis.api.symbols.isSubClassOf
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtReturnExpression
import org.jetbrains.kotlin.psi.KtTreeVisitorVoid
import org.jetbrains.kotlin.psi.KtWhenExpression

/** What the code of a definition returns. See [nz.adjmunro.toolbelt.verticalmap.Definition]. */
internal class Made(val makes: List<KtClassOrObject>, val wraps: List<KtClassOrObject>, val isMaker: Boolean, val passesOn: Boolean)

/** [type] is what the definition says it provides, if it does. */
context(_: KaSession)
internal fun made(results: List<KtExpression>, type: KtClassOrObject?): Made {
    val makes = LinkedHashSet<KtClassOrObject>()
    val wraps = LinkedHashSet<KtClassOrObject>()
    var isMaker = false
    var passesOn = false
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
            result.call()?.let { wraps += it.inner(type ?: made) }
        }
    }
    return Made(makes.toList(), wraps.toList(), isMaker, passesOn)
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
