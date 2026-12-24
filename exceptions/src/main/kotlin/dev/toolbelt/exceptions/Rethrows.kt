package dev.toolbelt.exceptions

import com.intellij.psi.PsiElement
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.expressions.expressionType
import org.jetbrains.kotlin.analysis.api.symbols.KaClassKind
import org.jetbrains.kotlin.analysis.api.symbols.findClass
import org.jetbrains.kotlin.analysis.api.types.defaultType
import org.jetbrains.kotlin.analysis.api.types.expandedSymbol
import org.jetbrains.kotlin.analysis.api.types.isMarkedNullable
import org.jetbrains.kotlin.analysis.api.types.isNothingType
import org.jetbrains.kotlin.analysis.api.types.isSubtypeOf
import org.jetbrains.kotlin.analysis.api.types.type
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtBinaryExpressionWithTypeRHS
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtBreakExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCatchClause
import org.jetbrains.kotlin.psi.KtContinueExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtIsExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtPostfixExpression
import org.jetbrains.kotlin.psi.KtPrefixExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtReturnExpression
import org.jetbrains.kotlin.psi.KtThrowExpression
import org.jetbrains.kotlin.psi.KtTypeReference
import org.jetbrains.kotlin.psi.KtWhenConditionIsPattern
import org.jetbrains.kotlin.psi.KtWhenConditionWithExpression
import org.jetbrains.kotlin.psi.KtWhenEntry
import org.jetbrains.kotlin.psi.KtWhenExpression
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType

/**
 * What has to be true of a caught exception for the code to get somewhere. Holds nothing from the
 * analysis session, so it can be cached.
 */
internal sealed interface Check {
    data class Is(val type: ClassId, val isInterface: Boolean) : Check
    data class All(val parts: List<Check>) : Check
    data class Any(val parts: List<Check>) : Check
    data class Not(val part: Check) : Check

    /** A condition about something else, such as `retries > 0`. */
    data object Unknown : Check

    companion object {
        val ALWAYS: Check = All(emptyList())
        val NEVER: Check = Any(emptyList())
    }
}

/** True or false if it holds for every exception of type [exception], or for none. Null if it depends. */
context(_: KaSession)
internal fun Check.answer(exception: ExceptionType): Boolean? = when (this) {
    is Check.Is -> answer(exception)
    is Check.Not -> part.answer(exception)?.not()
    is Check.All -> parts.map { it.answer(exception) }.let { answers -> if (false in answers) false else if (null in answers) null else true }
    is Check.Any -> parts.map { it.answer(exception) }.let { answers -> if (true in answers) true else if (null in answers) null else false }
    Check.Unknown -> null
}

context(_: KaSession)
private fun Check.Is.answer(exception: ExceptionType): Boolean? {
    if (exception.isSubtypeOf(type)) return true
    // Any subclass may implement it.
    if (isInterface) return null
    val checked = findClass(type)?.defaultType?.asException() ?: return null
    // Of an Exception, only the part that isn't a RuntimeException matters here.
    if (checked.isCancellation() || checked.isUnchecked()) return false
    // With no class in common, nothing can be both.
    return if (checked.isSubtypeOf(exception)) null else false
}

/** One type that a `try` catches. [rethrows] says when an exception gets out of the `catch` again. */
internal data class Caught(val type: ClassId, val rethrows: List<Check> = emptyList()) {
    context(_: KaSession)
    fun covers(exception: ExceptionType): Boolean =
        exception.isSubtypeOf(type) && rethrows.all { it.answer(exception) == false }
}

/** `catch (e: IOException) { log(e); throw e }` catches nothing as far as the caller can tell. */
context(_: KaSession)
internal fun List<KtCatchClause>.caught(): List<Caught> {
    val rethrows = ArrayList<Check>()
    return mapNotNull { clause ->
        val type = clause.caughtException()?.classId ?: return@mapNotNull null
        // Only the first clause that matches runs, so what it rethrows doesn't reach a later one.
        clause.catchBody?.collectDescendantsOfType<KtThrowExpression>().orEmpty()
            .flatMap { it.thrownExpression?.results().orEmpty() }
            .filter { it.refersTo(clause) }
            .mapTo(rethrows) { Check.All(listOf(Check.Is(type, isInterface = false), clause.checksBefore(it))) }
        Caught(type, rethrows.toList())
    }
}

/** What must be true of the exception this clause caught for [expression], somewhere in its body, to run. */
context(_: KaSession)
internal fun KtCatchClause.checksBefore(expression: KtExpression): Check = CatchChecks(this).before(expression)

/** Reads the conditions on one caught exception. A catch parameter can't be reassigned, so they stay true. */
private class CatchChecks(private val clause: KtCatchClause) {
    context(_: KaSession)
    fun before(expression: KtExpression): Check {
        val checks = ArrayList<Check>()
        var child = expression as PsiElement
        while (child != clause.catchBody) {
            val parent = child.parent ?: break
            when (parent) {
                is KtBlockExpression -> parent.statements.takeWhile { it != child }.mapTo(checks) { it.completes() }
                is KtBinaryExpression -> if (child == parent.right) when (parent.operationToken) {
                    KtTokens.ANDAND -> checks += parent.left.holds()
                    KtTokens.OROR -> checks += !parent.left.holds()
                    // `e as? IOException ?: throw e`
                    KtTokens.ELVIS -> checks += !parent.left.isNotNull()
                }
                is KtWhenEntry -> {
                    val whole = parent.parent as KtWhenExpression
                    whole.entries.takeWhile { it != parent }.mapTo(checks) { !it.matches(whole) }
                    if (child == parent.expression) checks += parent.matches(whole)
                }
                else -> {
                    // The branches of an `if` sit in a node of their own.
                    val whole = parent.parent as? KtIfExpression
                    if (whole != null && whole.then?.parent == parent) checks += whole.condition.holds()
                    if (whole != null && whole.`else`?.parent == parent) checks += !whole.condition.holds()
                }
            }
            child = parent
        }
        return Check.All(checks.filter { it != Check.ALWAYS }.distinct())
    }

    /** When the code after this statement runs. */
    context(_: KaSession)
    private fun KtExpression?.completes(): Check = when (this) {
        is KtReturnExpression, is KtThrowExpression, is KtBreakExpression, is KtContinueExpression -> Check.NEVER
        is KtParenthesizedExpression -> expression.completes()
        is KtBlockExpression -> Check.All(statements.map { it.completes() }.filter { it != Check.ALWAYS })
        is KtIfExpression -> {
            val then = then.completes()
            val otherwise = `else`.completes()
            if (then == Check.ALWAYS && otherwise == Check.ALWAYS) {
                Check.ALWAYS
            } else {
                val condition = condition.holds()
                Check.Any(listOf(Check.All(listOf(condition, then)), Check.All(listOf(!condition, otherwise))))
            }
        }
        is KtWhenExpression -> {
            val entries = entries.map { it.expression.completes() }
            if (entries.all { it == Check.ALWAYS }) Check.ALWAYS else Check.Any(ways(entries))
        }
        is KtBinaryExpression -> when (operationToken) {
            KtTokens.ELVIS -> if (right.completes() == Check.NEVER) left.isNotNull() else Check.ALWAYS
            KtTokens.ANDAND -> if (right.completes() == Check.NEVER) !left.holds() else Check.ALWAYS
            KtTokens.OROR -> if (right.completes() == Check.NEVER) left.holds() else Check.ALWAYS
            KtTokens.EQ -> right.completes()
            else -> Check.ALWAYS
        }
        is KtProperty -> if (isLocal) initializer.completes() else Check.ALWAYS
        // error("") and exitProcess(1)
        is KtCallExpression, is KtQualifiedExpression ->
            if (expressionType?.let { it.isNothingType && !it.isMarkedNullable } == true) Check.NEVER else Check.ALWAYS
        else -> Check.ALWAYS
    }

    /** One for each entry of a `when`, given when the code after that entry runs, and one for no match. */
    context(_: KaSession)
    private fun KtWhenExpression.ways(completes: List<Check>): List<Check> {
        val matches = entries.map { it.matches(this) }
        val taken = matches.mapIndexed { index, match -> Check.All(matches.take(index).map { !it } + match + completes[index]) }
        return taken + Check.All(matches.map { !it })
    }

    context(_: KaSession)
    private fun KtWhenEntry.matches(whole: KtWhenExpression): Check {
        val subject = whole.subjectExpression
        val pattern = if (isElse) Check.ALWAYS else Check.Any(
            conditions.map { condition ->
                when (condition) {
                    is KtWhenConditionIsPattern -> {
                        val check = if (subject.isCaught()) condition.typeReference.check() else Check.Unknown
                        if (condition.isNegated) !check else check
                    }
                    is KtWhenConditionWithExpression -> if (subject == null) condition.expression.holds() else Check.Unknown
                    else -> Check.Unknown
                }
            },
        )
        val guard = guard ?: return pattern
        return Check.All(listOf(pattern, guard.getExpression().holds()))
    }

    context(_: KaSession)
    private fun KtExpression?.holds(): Check = when (this) {
        is KtParenthesizedExpression -> expression.holds()
        is KtIsExpression -> {
            val check = if (leftHandSide.isCaught()) typeReference.check() else Check.Unknown
            if (isNegated) !check else check
        }
        is KtPrefixExpression -> if (operationToken == KtTokens.EXCL) !baseExpression.holds() else Check.Unknown
        is KtBinaryExpression -> when (operationToken) {
            KtTokens.ANDAND -> Check.All(listOf(left.holds(), right.holds()))
            KtTokens.OROR -> Check.Any(listOf(left.holds(), right.holds()))
            else -> Check.Unknown
        }
        // `val isNetwork = e is IOException`
        is KtNameReferenceExpression -> localValue()?.holds() ?: Check.Unknown
        else -> Check.Unknown
    }

    /** `e as? IOException` */
    context(_: KaSession)
    private fun KtExpression?.isNotNull(): Check = when (this) {
        is KtParenthesizedExpression -> expression.isNotNull()
        is KtBinaryExpressionWithTypeRHS ->
            if (operationReference.getReferencedNameElementType() == KtTokens.AS_SAFE && left.isCaught()) right.check() else Check.Unknown
        else -> Check.Unknown
    }

    context(_: KaSession)
    private fun KtTypeReference?.check(): Check {
        val symbol = this?.type?.expandedSymbol ?: return Check.Unknown
        val classId = symbol.classId ?: return Check.Unknown
        return Check.Is(classId, symbol.classKind == KaClassKind.INTERFACE)
    }

    /** The exception, or a `val` it was put in. */
    private fun KtExpression?.isCaught(): Boolean = when (this) {
        is KtParenthesizedExpression -> expression.isCaught()
        is KtProperty -> !isVar && initializer.isCaught()
        is KtNameReferenceExpression -> refersTo(clause) || localValue().isCaught()
        else -> false
    }

    private fun KtNameReferenceExpression.localValue(): KtExpression? =
        (mainReference.resolve() as? KtProperty)?.takeIf { it.isLocal && !it.isVar }?.initializer

    private operator fun Check.not(): Check = if (this is Check.Not) part else Check.Not(this)
}

/** Not a variable further in that happens to have the same name. */
internal fun KtExpression.refersTo(clause: KtCatchClause): Boolean =
    this is KtNameReferenceExpression && getReferencedName() == clause.catchParameter?.name && mainReference.resolve() == clause.catchParameter

/**
 * The expressions this one may evaluate to. After `throw` the compiler gives `a!!`, `a ?: b` and `if`
 * the expected type, Throwable, so only the parts tell us what is thrown.
 */
internal fun KtExpression.results(): List<KtExpression> = when (this) {
    is KtParenthesizedExpression -> expression?.results().orEmpty()
    is KtPostfixExpression -> if (operationToken == KtTokens.EXCLEXCL) baseExpression?.results().orEmpty() else listOf(this)
    is KtBinaryExpression -> if (operationToken == KtTokens.ELVIS) left?.results().orEmpty() + right?.results().orEmpty() else listOf(this)
    is KtIfExpression -> then?.results().orEmpty() + `else`?.results().orEmpty()
    is KtWhenExpression -> entries.flatMap { it.expression?.results().orEmpty() }
    is KtBlockExpression -> statements.lastOrNull()?.results().orEmpty()
    else -> listOf(this)
}
