package nz.adjmunro.toolbelt.exceptions

import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import com.intellij.psi.util.PsiModificationTracker
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.annotations.KaAnnotated
import org.jetbrains.kotlin.analysis.api.components.resolveToCall
import org.jetbrains.kotlin.analysis.api.expressions.expressionType
import org.jetbrains.kotlin.analysis.api.resolution.KaExplicitReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.KaFunctionCall
import org.jetbrains.kotlin.analysis.api.resolution.KaImplicitReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.KaReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.successfulFunctionCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaConstructorSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSamConstructorSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaValueParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.allOverriddenSymbols
import org.jetbrains.kotlin.analysis.api.symbols.symbol
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.isSubtypeOf
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.idea.searching.inheritors.hasAnyOverridings
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.psi.KtAnnotatedExpression
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtCallElement
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCatchClause
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtDeclarationWithBody
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFunctionLiteral
import org.jetbrains.kotlin.psi.KtLabeledExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtThisExpression
import org.jetbrains.kotlin.psi.KtThrowExpression
import org.jetbrains.kotlin.psi.KtTryExpression
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.KtValueArgumentName
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType

/** What happens to an exception that leaves a lambda. */
internal sealed interface LambdaRun {
    /** It carries on from the call the lambda was passed to. */
    data object InPlace : LambdaRun

    /**
     * The callee calls the lambda once per entry, inside a `try` that catches these classes. An
     * exception is handled if every entry covers it. Any other goes the way of [afterwards].
     */
    data class Catches(val calls: List<Set<Caught>>, val afterwards: LambdaRun) : LambdaRun

    /** The functional interface's method declares these. We don't know who calls it. */
    class Declares(val types: List<ExceptionType>) : LambdaRun

    /** It fails the coroutine scope this other lambda belongs to. */
    class JoinsScope(val scope: KtLambdaExpression) : LambdaRun

    /** Nothing around the lambda can catch it. */
    data object Detached : LambdaRun

    /** Somebody else gets it later, so there is nothing to say here. */
    data object Silent : LambdaRun

    data object Unknown : LambdaRun
}

/** A lambda or function reference, and the call it is an argument of. */
internal class LambdaArgument(val call: KaFunctionCall<*>, val parameter: KaValueParameterSymbol) {
    val function: KaFunctionSymbol get() = call.symbol

    /** The name used in the user's notes. A constructor goes by its class. */
    val functionName: String?
        get() = when (val function = function) {
            is KaConstructorSymbol -> function.containingClassId?.asSingleFqName()?.asString()
            else -> function.callableId?.asSingleFqName()?.asString()
        }
    val parameterName: String get() = parameter.name.asString()
}

/** Decides how a callee treats the lambdas passed to it. */
internal class LambdaRules(project: Project) {
    private val notes = LambdaNotes.of(project)

    /** [lambda] is a lambda, an anonymous function, a function reference or a function-typed parameter. */
    context(_: KaSession)
    fun argument(lambda: KtExpression): LambdaArgument? {
        val outer = lambda.withWrappers()
        val parent = outer.last().parent
        val call: KtElement = when {
            parent is KtValueArgument -> parent.getStrictParentOfType<KtCallElement>()
            parent is KtBinaryExpression && parent.right == outer.last() -> parent
            else -> null
        } ?: return null
        val resolved = call.resolveToCall()?.successfulFunctionCallOrNull() ?: return null
        val mapping = resolved.valueArgumentMapping
        val parameter = outer.firstNotNullOfOrNull { mapping[it] } ?: return null
        return LambdaArgument(resolved, parameter.symbol)
    }

    context(_: KaSession)
    fun classify(lambda: KtExpression): LambdaRun = classify(lambda, reading = emptyList())

    /** [reading] is the parameters whose functions we are in the middle of, outermost first. */
    context(_: KaSession)
    private fun classify(lambda: KtExpression, reading: List<KtParameter>): LambdaRun {
        val outer = lambda.withWrappers().last()
        if ((outer.parent as? KtCallExpression)?.calleeExpression == outer) return LambdaRun.InPlace
        // The callee is missing: half-written code, or a project that hasn't synced. It has its own error.
        val argument = argument(lambda) ?: return if (lambda.isArgument()) LambdaRun.Silent else LambdaRun.Unknown
        val function = argument.function
        val parameter = argument.parameter

        fromUser(argument)?.let { return it }
        fromBundledList(argument, lambda)?.let { return it }
        // execute(Runnable { io() }) is the same as execute { io() }.
        val converted = lambda.takeIf { function is KaSamConstructorSymbol }?.getStrictParentOfType<KtCallExpression>()?.outermostTarget()
        converted?.let { call -> argument(call)?.let { fromBundledList(it, call) } }?.let { return it }
        val isInline = function is KaNamedFunctionSymbol && function.isInline
        if (function.isComposable() && !isInline) return LambdaRun.Detached
        // Before the signature, because an inline function may catch what its lambda throws.
        (parameter.psi as? KtParameter)?.let { fromSource(it, reading) }?.takeIf { it != LambdaRun.Unknown }?.let { return it }
        if (function.contractRunsInPlace(parameter)) return LambdaRun.InPlace
        if (isInline && !parameter.isNoinline && !parameter.isCrossinline) return LambdaRun.InPlace
        interfaceMethod(argument)?.let { method ->
            return LambdaRun.Declares(declaredExceptions(method, lambda))
        }
        return LambdaRun.Unknown
    }

    context(_: KaSession)
    private fun fromUser(argument: LambdaArgument): LambdaRun? {
        val noted = argument.functionName?.let { notes.find(it, argument.parameterName) }
        val annotations = argument.parameter.annotations.mapNotNull { it.classId?.asSingleFqName()?.asString() }
        return when {
            noted == LambdaNote.RUNS_IN_PLACE || annotations.any { it in CSENSE_RETHROWS } -> LambdaRun.InPlace
            noted == LambdaNote.CATCHES_EVERYTHING || annotations.any { it in CSENSE_CATCHES } -> CATCHES_EVERYTHING
            else -> null
        }
    }

    /** Only behaviour that no signature or contract shows. */
    context(_: KaSession)
    private fun fromBundledList(argument: LambdaArgument, lambda: KtExpression): LambdaRun? {
        val function = argument.function
        val name = argument.functionName ?: return null
        fun overrides(names: Set<String>) = name in names || function.allOverriddenSymbols.any { it.fqName() in names }
        return when {
            name in CATCH_ALL_FUNCTIONS -> CATCHES_EVERYTHING
            name in IN_PLACE_FUNCTIONS || function is KaConstructorSymbol && ARRAY_CLASS.matches(name) -> LambdaRun.InPlace
            name == "kotlinx.coroutines.launch" -> coroutine(argument, lambda, onOwn = LambdaRun.Detached)
            // await() throws it again, wherever that is.
            name == "kotlinx.coroutines.async" -> coroutine(argument, lambda, onOwn = LambdaRun.Silent)
            function.callableId?.packageName?.asString() == "kotlinx.coroutines.flow" ->
                // The collector gets it, often through catch().
                if (function.returnType.isSubtypeOf(FLOW)) LambdaRun.Silent else LambdaRun.InPlace
            // Looking up what a function overrides costs more than its name, so check that first.
            name.substringAfterLast('.') !in MEMBER_NAMES -> null
            overrides(DETACHED_FUNCTIONS) -> LambdaRun.Detached
            // The Future keeps it for whoever calls get().
            overrides(FUTURE_FUNCTIONS) -> LambdaRun.Silent
            overrides(IN_PLACE_MEMBERS) -> LambdaRun.InPlace
            else -> null
        }
    }

    /** `launch` and `async`: a failure goes to the scope they are called on, past any `try` in between. */
    context(_: KaSession)
    private fun coroutine(argument: LambdaArgument, lambda: KtExpression, onOwn: LambdaRun): LambdaRun {
        val receiver = argument.call.extensionReceiver ?: argument.call.dispatchReceiver
        val scope = scopeLambda(receiver)
        if (scope != null) {
            val opener = argument(scope) ?: return LambdaRun.Unknown
            when {
                opener.functionName in SCOPE_FUNCTIONS -> return LambdaRun.JoinsScope(scope)
                // supervisorScope lets its children fail alone, and with(viewModelScope) only borrows a scope.
                opener.functionName == "kotlinx.coroutines.supervisorScope" -> {}
                opener.function.callableId?.packageName?.asString() == "kotlin" -> {}
                else -> return LambdaRun.Unknown
            }
        }
        val contexts = argument.call.valueArgumentMapping.keys.filter { it != lambda && it !is KtLambdaExpression } +
            listOfNotNull((receiver as? KaExplicitReceiverValue)?.expression)
        return if (contexts.any { hasExceptionHandler(it, HashSet()) }) LambdaRun.Silent else onOwn
    }

    context(_: KaSession)
    private fun scopeLambda(receiver: KaReceiverValue?): KtLambdaExpression? {
        val owner = when (receiver) {
            is KaImplicitReceiverValue -> receiver.symbol.psi
            is KaExplicitReceiverValue -> (receiver.expression as? KtThisExpression)?.owner()
            else -> null
        }
        return owner as? KtLambdaExpression ?: (owner as? KtFunctionLiteral)?.parent as? KtLambdaExpression
    }

    /** `Dispatchers.IO + handler`, or a `val` in the same file that was set to something like it. */
    context(_: KaSession)
    private fun hasExceptionHandler(context: KtExpression, seen: MutableSet<KtProperty>): Boolean =
        (listOf(context) + context.collectDescendantsOfType<KtExpression>()).any { part ->
            if (part.expressionType?.isSubtypeOf(EXCEPTION_HANDLER) == true) return@any true
            val property = (part as? KtNameReferenceExpression)?.mainReference?.resolve() as? KtProperty
            if (property == null || property.isVar || property.containingFile != context.containingFile || !seen.add(property)) return@any false
            (property.initializer ?: property.delegateExpression)?.let { hasExceptionHandler(it, seen) } == true
        }

    context(_: KaSession)
    private fun interfaceMethod(argument: LambdaArgument): KaNamedFunctionSymbol? {
        val function = argument.function
        val type: KaType = if (function is KaSamConstructorSymbol) function.returnType else argument.parameter.returnType
        return type.interfaceMethod()
    }

    context(_: KaSession)
    private fun fromSource(parameter: KtParameter, reading: List<KtParameter>): LambdaRun? {
        // Recursion, such as a retry or a tree walk. The calls we find on the way round are all there are.
        if (parameter in reading) return NEVER_CALLED
        val function = parameter.ownerFunction as? KtNamedFunction ?: return null
        if (function.containingKtFile.isCompiled || !function.hasBody()) return null
        // There is no telling which version runs, so don't guess.
        if (function.isOverridden()) return LambdaRun.Silent
        if (reading.size >= MAX_FUNCTIONS) return null
        // Further in, the answer depends on where we came from, so only the first is worth keeping.
        if (reading.isNotEmpty()) return readBody(function, parameter, reading)
        return CachedValuesManager.getCachedValue(parameter) {
            CachedValueProvider.Result.create(
                LambdaRules(function.project).readBody(function, parameter, outer = emptyList()),
                LambdaNotes.dependencies(function.project) + PsiModificationTracker.MODIFICATION_COUNT,
            )
        }
    }

    /** Follows each use of [parameter] outwards, collecting what the `try` blocks around it catch. */
    private fun readBody(function: KtNamedFunction, parameter: KtParameter, outer: List<KtParameter>): LambdaRun = analyze(function) {
        val reading = outer + parameter
        val name = parameter.name ?: return@analyze LambdaRun.Unknown
        val runs = ArrayList<Run>()
        for (use in function.collectDescendantsOfType<KtNameReferenceExpression> { it.getReferencedName() == name }) {
            if (!use.refersTo(parameter) || use.isNullCheck()) continue
            val call = use.directCall()
            if (call != null) runs += follow(call, function, reading) else runs += leave(use, function, reading, emptySet())
        }
        val afterwards = runs.map { it.afterwards }.distinct().singleOrNull() ?: LambdaRun.Unknown
        when {
            runs.isEmpty() -> NEVER_CALLED
            runs.all { it.caught.isEmpty() } -> afterwards
            else -> LambdaRun.Catches(runs.map { it.caught }.distinct(), afterwards)
        }
    }

    /** One way the lambda gets called: what catches its exceptions, and where the others go. */
    private class Run(val caught: Set<Caught>, val afterwards: LambdaRun)

    context(_: KaSession)
    private fun follow(from: KtElement, function: KtNamedFunction, reading: List<KtParameter>, caughtInside: Set<Caught> = emptySet()): List<Run> {
        var caught = caughtInside
        var child: PsiElement = from
        while (child != function) {
            val parent = child.parent ?: break
            when (parent) {
                is KtTryExpression -> if (child == parent.tryBlock) {
                    caught = caught + parent.catchClauses.caught()
                }
                is KtLambdaExpression -> return leave(parent, function, reading, caught)
                is KtNamedFunction -> if (parent != function) return listOf(Run(caught, LambdaRun.Unknown))
                is KtClassOrObject -> return listOf(Run(caught, LambdaRun.Unknown))
            }
            child = parent
        }
        return listOf(Run(caught, LambdaRun.InPlace))
    }

    /** Carries on from a lambda inside [function], or from the place where it passes its own lambda on. */
    context(_: KaSession)
    private fun leave(lambda: KtExpression, function: KtNamedFunction, reading: List<KtParameter>, caught: Set<Caught>): List<Run> =
        when (val run = classify(lambda, reading)) {
            LambdaRun.InPlace -> follow(lambda, function, reading, caught)
            is LambdaRun.Catches -> run.calls.flatMap {
                if (run.afterwards == LambdaRun.InPlace) follow(lambda, function, reading, caught + it) else listOf(Run(caught + it, run.afterwards))
            }
            is LambdaRun.JoinsScope -> leave(run.scope, function, reading, caught)
            LambdaRun.Silent -> listOf(Run(caught + Caught(THROWABLE), LambdaRun.InPlace))
            LambdaRun.Detached -> listOf(Run(caught, LambdaRun.Detached))
            LambdaRun.Unknown, is LambdaRun.Declares -> listOf(Run(caught, LambdaRun.Unknown))
        }

    private companion object {
        const val MAX_FUNCTIONS = 3
        val CATCHES_EVERYTHING = LambdaRun.Catches(listOf(setOf(Caught(THROWABLE))), LambdaRun.InPlace)

        /** So it never throws either. */
        val NEVER_CALLED = LambdaRun.Catches(emptyList(), LambdaRun.InPlace)
        val FLOW = ClassId.fromString("kotlinx/coroutines/flow/Flow")
        val EXCEPTION_HANDLER = ClassId.fromString("kotlinx/coroutines/CoroutineExceptionHandler")
        val ARRAY_CLASS = Regex("""kotlin\.\w*Array""")

        val CSENSE_PACKAGES = listOf("csense.kotlin.annotations.exceptions", "org.csenseoss.kotlin.annotations.exceptions")
        val CSENSE_RETHROWS = CSENSE_PACKAGES.map { "$it.RethrowsExceptions" }.toSet()
        val CSENSE_CATCHES = CSENSE_PACKAGES.map { "$it.CatchesExceptions" }.toSet()

        val CATCH_ALL_FUNCTIONS = setOf(
            "kotlin.runCatching",
            "kotlin.mapCatching",
            "kotlin.recoverCatching",
            "kotlin.test.assertFails",
            "kotlin.test.assertFailsWith",
            "org.junit.Assert.assertThrows",
            "org.junit.jupiter.api.Assertions.assertThrows",
            "org.junit.jupiter.api.assertThrows",
        )
        val IN_PLACE_FUNCTIONS = setOf(
            "kotlinx.coroutines.suspendCancellableCoroutine",
            "kotlinx.coroutines.runInterruptible",
            "kotlinx.coroutines.withTimeoutOrNull",
            "kotlin.coroutines.suspendCoroutine",
            "kotlin.comparisons.compareValuesBy",
            "kotlin.collections.binarySearch",
            "kotlin.collections.chunked",
            "kotlin.collections.elementAtOrElse",
            "kotlin.collections.joinTo",
            "kotlin.collections.joinToString",
            "kotlin.collections.removeAll",
            "kotlin.collections.retainAll",
            "kotlin.collections.sortBy",
            "kotlin.collections.sortByDescending",
            "kotlin.collections.sortedBy",
            "kotlin.collections.sortedByDescending",
            "kotlin.collections.windowed",
            "kotlin.io.forEachBlock",
            "kotlin.io.forEachLine",
            "kotlin.sequences.elementAtOrElse",
            "kotlin.sequences.joinTo",
            "kotlin.sequences.joinToString",
            "kotlin.text.Regex.replace",
            "kotlin.text.chunked",
            "kotlin.text.replace",
            "kotlin.text.windowed",
        )

        /** The JDK's, which other classes override. Kotlin has its own names for the JDK's collections. */
        val IN_PLACE_MEMBERS = setOf(
            "kotlin.collections.Iterable.forEach",
            "kotlin.collections.Iterator.forEachRemaining",
            "kotlin.collections.Map.forEach",
            "kotlin.collections.MutableCollection.removeIf",
            "kotlin.collections.MutableList.replaceAll",
            "kotlin.collections.MutableMap.compute",
            "kotlin.collections.MutableMap.computeIfAbsent",
            "kotlin.collections.MutableMap.computeIfPresent",
            "kotlin.collections.MutableMap.merge",
            "kotlin.collections.MutableMap.replaceAll",
            "java.util.Optional.filter",
            "java.util.Optional.flatMap",
            "java.util.Optional.ifPresent",
            "java.util.Optional.ifPresentOrElse",
            "java.util.Optional.map",
            "java.util.Optional.or",
            "java.util.Optional.orElseGet",
            "java.util.Optional.orElseThrow",
        )
        val FUTURE_FUNCTIONS = setOf(
            "java.util.concurrent.CompletableFuture.runAsync",
            "java.util.concurrent.CompletableFuture.supplyAsync",
            "java.util.concurrent.ExecutorService.submit",
        )
        val DETACHED_FUNCTIONS = setOf(
            "kotlin.concurrent.thread",
            "java.lang.Thread",
            "java.util.concurrent.Executor.execute",
        )
        val MEMBER_NAMES = (IN_PLACE_MEMBERS + FUTURE_FUNCTIONS + DETACHED_FUNCTIONS).map { it.substringAfterLast('.') }.toSet()
        val SCOPE_FUNCTIONS = setOf(
            "kotlinx.coroutines.coroutineScope",
            "kotlinx.coroutines.withContext",
            "kotlinx.coroutines.withTimeout",
            "kotlinx.coroutines.withTimeoutOrNull",
            "kotlinx.coroutines.runBlocking",
            "kotlinx.coroutines.launch",
            "kotlinx.coroutines.async",
            "kotlinx.coroutines.flow.channelFlow",
            "kotlinx.coroutines.flow.callbackFlow",
        )
    }
}

private val COMPOSABLE = ClassId.fromString("androidx/compose/runtime/Composable")

internal fun KaAnnotated.isComposable(): Boolean = annotations.any { it.classId == COMPOSABLE }

internal fun KtExpression.isArgument(): Boolean {
    val outer = withWrappers().last()
    val parent = outer.parent
    return parent is KtValueArgument || parent is KtBinaryExpression && parent.right == outer && parent.operationToken == KtTokens.IDENTIFIER
}

private fun KaCallableSymbol.fqName(): String? = callableId?.asSingleFqName()?.asString()

/** The expression with the labels, brackets and annotations around it, innermost first. */
internal fun KtExpression.withWrappers(): List<KtExpression> = generateSequence(this) {
    it.parent as? KtParenthesizedExpression ?: it.parent as? KtLabeledExpression ?: it.parent as? KtAnnotatedExpression
}.toList()

/** The call when this name is what gets called: `b()`, `x.b()`, `b.invoke()`, `b?.invoke()`. */
internal fun KtNameReferenceExpression.directCall(): KtElement? {
    val parent = parent
    if (parent is KtCallExpression && parent.calleeExpression == this) return parent
    if (parent !is KtQualifiedExpression || parent.receiverExpression != this) return null
    val selector = parent.selectorExpression as? KtCallExpression ?: return null
    return parent.takeIf { selector.calleeExpression?.text == "invoke" }
}

private fun KtNameReferenceExpression.isNullCheck(): Boolean {
    val binary = parent as? KtBinaryExpression ?: return false
    return binary.operationToken in setOf(KtTokens.EQEQ, KtTokens.EXCLEQ, KtTokens.EQEQEQ, KtTokens.EXCLEQEQEQ)
}

/** Not `x.b`, a `b` declared further in, or the name in `f(b = 1)`. */
internal fun KtExpression.refersTo(declaration: KtNamedDeclaration?): Boolean =
    this is KtNameReferenceExpression && getReferencedName() == declaration?.name && parent !is KtValueArgumentName &&
        // A call of a variable resolves to `invoke` as well.
        mainReference.multiResolve(false).any { it.element == declaration }

/** Whether another class in the project has a version of its own. */
private fun KtNamedFunction.isOverridden(): Boolean = canBeOverridden() && CachedValuesManager.getCachedValue(this) {
    CachedValueProvider.Result.create(hasAnyOverridings(), PsiModificationTracker.MODIFICATION_COUNT)
}

private fun KtNamedFunction.canBeOverridden(): Boolean {
    val owner = parent.parent as? KtClassOrObject ?: return false
    if (hasModifier(KtTokens.PRIVATE_KEYWORD) || hasModifier(KtTokens.FINAL_KEYWORD)) return false
    val open = hasModifier(KtTokens.OPEN_KEYWORD) || hasModifier(KtTokens.OVERRIDE_KEYWORD) ||
        owner is KtClass && owner.isInterface()
    val ownerIsFinal = owner !is KtClass || !owner.isInterface() &&
        listOf(KtTokens.OPEN_KEYWORD, KtTokens.ABSTRACT_KEYWORD, KtTokens.SEALED_KEYWORD).none(owner::hasModifier)
    return open && !ownerIsFinal
}

context(_: KaSession)
internal fun KtCatchClause.caughtException(): ExceptionType? = catchParameter?.symbol?.returnType?.asException()

internal val KtDeclarationWithBody.isAnonymousFunction: Boolean get() = this is KtNamedFunction && nameIdentifier == null
