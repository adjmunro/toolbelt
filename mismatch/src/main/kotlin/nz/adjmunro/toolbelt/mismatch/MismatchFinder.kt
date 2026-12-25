package nz.adjmunro.toolbelt.mismatch

import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.progress.ProgressManager
import com.intellij.psi.PsiElement
import org.jetbrains.kotlin.KtNodeTypes
import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.components.KaDiagnosticCheckerFilter
import org.jetbrains.kotlin.analysis.api.diagnostics.KaDiagnosticWithPsi
import org.jetbrains.kotlin.analysis.api.fir.diagnostics.KaFirDiagnostic
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.psi.KtAnnotatedExpression
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtDestructuringDeclaration
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtForExpression
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtLabeledExpression
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtPrefixExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtTryExpression
import org.jetbrains.kotlin.psi.KtWhenExpression
import org.jetbrains.kotlin.lexer.KtTokens
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentHashMap

/**
 * Reads the type errors the compiler found in a file.
 *
 * This asks for the same diagnostics, with the same filter, as the Kotlin highlighter. The Analysis API keeps
 * them until the code changes, so after the highlighter has run this costs next to nothing.
 */
object MismatchFinder {
    /** [read] is only there for tests. */
    fun find(
        file: KtFile,
        read: KaSession.(KaDiagnosticWithPsi<*>) -> List<Mismatch> = { mismatches(it) },
    ): List<Mismatch> = analyze(file) {
        file.collectDiagnostics(KaDiagnosticCheckerFilter.ONLY_COMMON_CHECKERS)
            .flatMap { guarded { read(it) } }
            .distinctBy { it.range to it.diff }
    }

    /** One error that can't be read, say after an update to the Kotlin plugin, must not cost the file its other hints. */
    private fun guarded(read: () -> List<Mismatch>): List<Mismatch> {
        ProgressManager.checkCanceled()
        return try {
            read()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            report(e)
            emptyList()
        } catch (e: LinkageError) {
            report(e)
            emptyList()
        }
    }

    /** This runs on every pass, so the same problem would fill the log. */
    private fun report(problem: Throwable) {
        if (reported.add("${problem.javaClass.name} ${problem.stackTrace.firstOrNull()}")) LOG.error("Can't read a type mismatch", problem)
    }

    private val reported: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val LOG = logger<MismatchFinder>()

    private fun KaSession.mismatches(diagnostic: KaDiagnosticWithPsi<*>): List<Mismatch> =
        typeError(diagnostic)?.let { mismatches(it) }.orEmpty()

    /**
     * [expected] and [actual] as the compiler gives them. A null [actual] stands for the `null` literal.
     * [place] is what the hint is about, which is often not the element that carries the error.
     */
    private class TypeError(
        val place: PsiElement,
        val expected: TypeNode,
        val actual: TypeNode,
        val position: Position = Position.PRODUCES,
    )

    /**
     * Left out on purpose, because there is no pair of types to compare:
     *
     * - UNSAFE_CALL and its operator, infix and invoke forms: the fix is always `?.` or `!!`, and the red dot
     *   already says so.
     * - NONE_APPLICABLE, INAPPLICABLE_CANDIDATE, DELEGATE_SPECIAL_FUNCTION_NONE_APPLICABLE: they carry the
     *   candidates, but not which type was wrong. If only one overload is close, the compiler reports
     *   ARGUMENT_TYPE_MISMATCH instead.
     * - EQUALITY_NOT_APPLICABLE, INCOMPATIBLE_TYPES, casts: two types that clash, but neither is the expected one.
     * - MEMBER_PROJECTED_OUT, SMARTCAST_IMPOSSIBLE: the types are fine, something else is wrong.
     * - The ON_INHERITANCE and BY_DELEGATION forms: two inherited members clash, and neither is in this file.
     */
    @OptIn(KaExperimentalApi::class)
    private fun KaSession.typeError(diagnostic: KaDiagnosticWithPsi<*>): TypeError? {
        val psi = diagnostic.psi
        return when (diagnostic) {
            is KaFirDiagnostic.ArgumentTypeMismatch -> error(psi, diagnostic.expectedType, diagnostic.actualType)
            is KaFirDiagnostic.ReturnTypeMismatch -> error(psi, diagnostic.expectedType, diagnostic.actualType)
            is KaFirDiagnostic.AssignmentTypeMismatch ->
                error((psi as? KtBinaryExpression)?.right ?: psi, diagnostic.expectedType, diagnostic.actualType)
            is KaFirDiagnostic.InitializerTypeMismatch -> error(initializer(psi), diagnostic.expectedType, diagnostic.actualType)
            is KaFirDiagnostic.FieldInitializerTypeMismatch ->
                error(diagnostic.psi.initializer ?: psi, diagnostic.expectedType, diagnostic.actualType)
            is KaFirDiagnostic.NullForNonnullType ->
                TypeError(psi, toNode(diagnostic.expectedType), toNode(builtinTypes.nullableNothing))
            is KaFirDiagnostic.TypeMismatch -> error(psi, diagnostic.expectedType, diagnostic.actualType)
            is KaFirDiagnostic.ThrowableTypeMismatch -> error(psi, builtinTypes.throwable, diagnostic.actualType)
            is KaFirDiagnostic.ConditionTypeMismatch -> error(psi, builtinTypes.boolean, diagnostic.actualType)
            is KaFirDiagnostic.ResultTypeMismatch -> error(psi, diagnostic.expectedType, diagnostic.actualType)
            is KaFirDiagnostic.CompareToTypeMismatch -> error(psi, builtinTypes.int, diagnostic.actualType)
            is KaFirDiagnostic.HasNextFunctionTypeMismatch -> error(psi, builtinTypes.boolean, diagnostic.actualType)
            is KaFirDiagnostic.DelegateSpecialFunctionReturnTypeMismatch ->
                error(psi, diagnostic.expectedType, diagnostic.actualType)
            is KaFirDiagnostic.ComponentFunctionReturnTypeMismatch ->
                error(component(psi, diagnostic.componentFunctionName.asString()), diagnostic.expectedType, diagnostic.destructingType)
            is KaFirDiagnostic.ExpectedParameterTypeMismatch ->
                error(psi, diagnostic.expectedType, diagnostic.actualType, Position.CONSUMES)
            is KaFirDiagnostic.WrongGetterReturnType -> error(psi, diagnostic.expectedType, diagnostic.actualType, Position.EXACT)
            is KaFirDiagnostic.WrongSetterParameterType -> error(psi, diagnostic.expectedType, diagnostic.actualType, Position.EXACT)
            is KaFirDiagnostic.ReturnTypeMismatchOnOverride -> override(psi, diagnostic.superFunction, diagnostic.function)
            is KaFirDiagnostic.PropertyTypeMismatchOnOverride -> override(psi, diagnostic.superProperty, diagnostic.property)
            is KaFirDiagnostic.VarTypeMismatchOnOverride ->
                override(psi, diagnostic.superVariable, diagnostic.variable, Position.EXACT)
            is KaFirDiagnostic.UpperBoundViolated -> error(psi, diagnostic.expectedUpperBound, diagnostic.actualType)
            is KaFirDiagnostic.UpperBoundViolatedInTypealiasExpansion ->
                error(psi, diagnostic.expectedUpperBound, diagnostic.actualType)
            is KaFirDiagnostic.UpperBoundViolatedInTypeOperatorOrParameterBoundsError ->
                error(psi, diagnostic.expectedUpperBound, diagnostic.actualType)
            // Java's own nullability annotations. Some of these are warnings, but they fail at run time all the same.
            is KaFirDiagnostic.JavaTypeMismatch -> error(psi, diagnostic.expectedType, diagnostic.actualType)
            is KaFirDiagnostic.TypeMismatchBasedOnJavaAnnotations -> error(psi, diagnostic.expectedType, diagnostic.actualType)
            is KaFirDiagnostic.NullabilityMismatchBasedOnExplicitTypeArgumentsForJava ->
                error(psi, diagnostic.expectedType, diagnostic.actualType)
            is KaFirDiagnostic.TypeMismatchWhenFlexibilityChanges -> error(psi, diagnostic.expectedType, diagnostic.actualType)
            is KaFirDiagnostic.UpperBoundViolatedBasedOnJavaAnnotations ->
                error(psi, diagnostic.expectedUpperBound, diagnostic.actualType)
            else -> null
        }
    }

    private fun KaSession.error(place: PsiElement, expected: KaType, actual: KaType, position: Position = Position.PRODUCES) =
        TypeError(place, toNode(expected), toNode(actual), position)

    /** The overridden member's type is written in terms of its own class's parameters, so fill them in first. */
    @OptIn(KaExperimentalApi::class)
    private fun KaSession.override(
        psi: PsiElement,
        overridden: KaCallableSymbol,
        own: KaCallableSymbol,
        position: Position = Position.PRODUCES,
    ): TypeError {
        val ownClass = own.containingDeclaration as? KaClassSymbol
        val superClass = overridden.containingDeclaration as? KaClassSymbol
        val expected = if (ownClass != null && superClass != null) {
            createInheritanceTypeSubstitutor(ownClass, superClass)?.substitute(overridden.returnType)
        } else {
            null
        }
        val place = (psi as? KtCallableDeclaration)?.typeReference ?: psi
        return error(place, expected ?: overridden.returnType, own.returnType, position)
    }

    private fun KaSession.mismatches(error: TypeError): List<Mismatch> {
        val expression = error.place as? KtExpression
        if (expression != null && error.position == Position.PRODUCES) {
            val branches = wrongBranches(expression, error.expected)
            if (branches.isNotEmpty()) return branches
        }
        return listOfNotNull(mismatch(error.place, error.expected, error.actual, diff(error) ?: return emptyList()))
    }

    private fun diff(error: TypeError): Diff? {
        diffTypes(error.expected, error.actual, error.position)?.let { return it }
        if (error.expected.hasUnknown || error.actual.hasUnknown) return null
        // The compiler sees a difference that the diff doesn't know about. Show both types as they are.
        return Different(Projection(error.expected), Projection(error.actual))
    }

    /**
     * For `if`, `when`, `try` and `?:` the compiler merges the branches into one type, such as
     * `Comparable<*> & Serializable`, and blames the whole expression. The branch at fault is what matters.
     */
    private fun KaSession.wrongBranches(expression: KtExpression, expected: TypeNode): List<Mismatch> {
        val branches = branches(expression)
        if (branches.singleOrNull()?.expression == expression) return emptyList()
        val wrong = branches.mapNotNull { branch ->
            // With another branch wrong, the compiler gives up on `1` being a Long and calls it an Int.
            if (branch.expression.isIntegerLiteral && (expected as? ClassNode)?.name in INTEGERS) return@mapNotNull null
            val type = toNode(branch.expression.expressionType ?: return@mapNotNull null)
            val actual = if (branch.neverNull) type.withNullable(false) else type
            diffTypes(expected, actual)?.let { mismatch(branch.expression, expected, actual, it) }
        }
        // All wrong in the same way: one hint on the whole says it better than one on each.
        val same = branches.size > 1 && wrong.size == branches.size && wrong.distinctBy { it.diff }.size == 1
        return if (same) emptyList() else wrong
    }

    private class Branch(val expression: KtExpression, val neverNull: Boolean = false)

    /** The expressions whose values [expression] can have, or just itself. */
    private fun branches(expression: KtExpression?): List<Branch> = when (expression) {
        null -> emptyList()
        is KtParenthesizedExpression -> branches(expression.expression)
        is KtLabeledExpression -> branches(expression.baseExpression)
        is KtAnnotatedExpression -> branches(expression.baseExpression)
        is KtBlockExpression -> branches(expression.statements.lastOrNull())
        is KtIfExpression -> branches(expression.then) + branches(expression.`else`)
        is KtWhenExpression -> expression.entries.flatMap { branches(it.expression) }
        is KtTryExpression -> branches(expression.tryBlock) + expression.catchClauses.flatMap { branches(it.catchBody) }
        is KtBinaryExpression ->
            if (expression.operationToken == KtTokens.ELVIS) {
                branches(expression.left).map { Branch(it.expression, neverNull = true) } + branches(expression.right)
            } else {
                listOf(Branch(expression))
            }
        else -> listOf(Branch(expression))
    }

    private val KtExpression.isIntegerLiteral: Boolean
        get() = node.elementType == KtNodeTypes.INTEGER_CONSTANT ||
            this is KtPrefixExpression && operationToken == KtTokens.MINUS && baseExpression?.isIntegerLiteral == true

    private fun mismatch(place: PsiElement, expected: TypeNode, actual: TypeNode, diff: Diff): Mismatch {
        val text = TypeText(Names(expected, actual), exact = true)
        return Mismatch(
            range = place.textRange,
            anchor = anchor(place).textRange.startOffset,
            label = label(place),
            diff = diff,
            fullExpected = text.type(expected),
            fullActual = text.type(actual),
        )
    }

    /**
     * The part of an expression that decides its type. For a chain of calls over several lines that is the last
     * call's name, and for a call with a long lambda it is the call and not the closing brace.
     */
    private fun anchor(place: PsiElement): PsiElement = when (place) {
        is KtParenthesizedExpression -> place.expression?.let(::anchor) ?: place
        is KtLabeledExpression -> place.baseExpression?.let(::anchor) ?: place
        is KtAnnotatedExpression -> place.baseExpression?.let(::anchor) ?: place
        is KtQualifiedExpression -> place.selectorExpression?.let(::anchor) ?: place
        is KtCallExpression -> place.calleeExpression ?: place
        is KtBinaryExpression -> place.operationReference
        // The text of a declaration starts with its comment and annotations.
        is KtNamedDeclaration -> place.nameIdentifier ?: place
        else -> place
    }

    private fun label(place: PsiElement): String {
        val call = when (place) {
            is KtQualifiedExpression -> place.selectorExpression as? KtCallExpression
            else -> place as? KtCallExpression
        }
        val text = (if (place is KtNamedDeclaration) anchor(place) else place).text.replace(WHITESPACE, " ")
        return when {
            text.length <= MAX_LABEL -> text
            call != null -> "${call.calleeExpression?.text.orEmpty().take(MAX_LABEL)}(…)"
            else -> text.take(MAX_LABEL - 1) + "…"
        }
    }

    private fun initializer(psi: PsiElement): PsiElement = when (psi) {
        is KtProperty -> psi.initializer
        // A default value, or the variable of a `for` loop.
        is KtParameter -> psi.defaultValue ?: psi.typeReference
        else -> null
    } ?: psi

    /**
     * The error sits on the value that is taken apart, or for a lambda on the variable itself. Point at the
     * variable. Only the nearest declaration will do: the value may contain others, or be inside another one.
     */
    private fun component(psi: PsiElement, function: String): PsiElement {
        val index = function.removePrefix("component").toIntOrNull() ?: return psi
        val parent = psi.parent
        val declaration = parent as? KtDestructuringDeclaration
            ?: (parent.parent as? KtForExpression)?.takeIf { it.loopRange == psi }?.destructuringDeclaration
        return declaration?.entries?.getOrNull(index - 1) ?: psi
    }

    private val WHITESPACE = Regex("\\s+")
    private const val MAX_LABEL = 14

    private val INTEGERS: Set<ClassName> =
        listOf("Byte", "Short", "Int", "Long", "UByte", "UShort", "UInt", "ULong").mapTo(HashSet()) { ClassName("kotlin", it) }
}
