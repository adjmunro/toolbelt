package nz.adjmunro.toolbelt.exceptions

import com.intellij.openapi.progress.ProgressManager
import com.intellij.psi.PsiElement
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import com.intellij.psi.util.PsiModificationTracker
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.components.resolveToCall
import org.jetbrains.kotlin.analysis.api.expressions.expressionType
import org.jetbrains.kotlin.analysis.api.resolution.KaCallableMemberCall
import org.jetbrains.kotlin.analysis.api.resolution.KaFunctionCall
import org.jetbrains.kotlin.analysis.api.resolution.KaVariableAccessCall
import org.jetbrains.kotlin.analysis.api.resolution.calls
import org.jetbrains.kotlin.analysis.api.resolution.successfulFunctionCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.successfulVariableAccessCall
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaConstructorSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSyntheticJavaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaVariableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.symbol
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtAnnotatedExpression
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtArrayAccessExpression
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCallableReferenceExpression
import org.jetbrains.kotlin.psi.KtCatchClause
import org.jetbrains.kotlin.psi.KtConstructorDelegationCall
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtDestructuringDeclarationEntry
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtForExpression
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtImportList
import org.jetbrains.kotlin.psi.KtLabeledExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtOperationExpression
import org.jetbrains.kotlin.psi.KtPackageDirective
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtPostfixExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPropertyAccessor
import org.jetbrains.kotlin.psi.KtPropertyDelegate
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtSecondaryConstructor
import org.jetbrains.kotlin.psi.KtSimpleNameExpression
import org.jetbrains.kotlin.psi.KtSuperTypeCallEntry
import org.jetbrains.kotlin.psi.KtThrowExpression
import org.jetbrains.kotlin.psi.KtTreeVisitorVoid
import org.jetbrains.kotlin.psi.KtTypeReference
import org.jetbrains.kotlin.psi.KtUnaryExpression
import org.jetbrains.kotlin.psi.KtWhenConditionInRange
import org.jetbrains.kotlin.psi.KtWhenExpression
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType

/** One expression that can throw. */
internal class ThrowSite(
    /** Where the exception starts. */
    val element: KtElement,
    /** What to underline. */
    val anchor: PsiElement,
    /** `read()`, for the message at the caller of a private function. Null for a `throw`. */
    val callee: String?,
    val exceptions: List<ExceptionType> = emptyList(),
    /**
     * Private and local functions called here, which also throw whatever we infer for them. A parameter
     * stands for its default value.
     */
    val inferFrom: List<KtDeclaration> = emptyList(),
    /** For `throw e` in a `catch (e: …)`. */
    val rethrown: Rethrown? = null,
    /** `::io` as an argument, which counts as the lambda `{ io() }`. */
    val isReference: Boolean = false,
)

/**
 * [type] is the static type of `e`, which a smart cast can make narrower than the clause's. [check] is
 * what the code before the `throw` found out about it.
 */
internal class Rethrown(val clause: KtCatchClause, val type: ExceptionType?, val check: Check)

/** Whether we work out what [this] throws instead of asking for `@Throws`. */
context(_: KaSession)
internal fun KtDeclaration.isInferred(): Boolean = when (this) {
    is KtNamedFunction -> !isAnonymousFunction && (isLocal || hasModifier(KtTokens.PRIVATE_KEYWORD)) && !symbol.hasThrowsAnnotation()
    is KtPropertyAccessor -> (property.isPrivateMember() || hasModifier(KtTokens.PRIVATE_KEYWORD)) && !symbol.hasThrowsAnnotation()
    is KtProperty -> hasDelegate() && isPrivateMember()
    else -> false
}

private fun KtProperty.isPrivateMember() = !isLocal && hasModifier(KtTokens.PRIVATE_KEYWORD)

/** `val read = { io() }` in a function, when all anyone does is call it. That makes it a local function. */
internal fun KtProperty.isLocalFunction(): Boolean = isLocal && !isVar && CachedValuesManager.getCachedValue(this) {
    val uses = parent.collectDescendantsOfType<KtNameReferenceExpression> { it.refersTo(this) }
    CachedValueProvider.Result.create(uses.isNotEmpty() && uses.all { it.directCall() != null }, PsiModificationTracker.MODIFICATION_COUNT)
}

/** The local `val` this lambda or anonymous function is the value of. */
internal fun KtExpression.localFunction(): KtProperty? {
    val value = withWrappers().last()
    return (value.parent as? KtProperty)?.takeIf { it.initializer == value && it.isLocalFunction() }
}

/** The `read` of `read()` or `read.invoke()`, if its lambda counts as a local function. */
private fun KtCallExpression.calledVariable(): KtProperty? {
    val name = (parent as? KtQualifiedExpression)?.takeIf { it.selectorExpression == this && calleeExpression?.text == "invoke" }?.receiverExpression
        ?: calleeExpression
    val variable = (name as? KtNameReferenceExpression)?.mainReference?.multiResolve(false)?.firstNotNullOfOrNull { it.element as? KtProperty }
    val value = variable?.initializer ?: return null
    return value.unwrapped()?.localFunction()
}

/** The lambda or anonymous function inside labels, brackets and annotations. */
private fun KtExpression.unwrapped(): KtExpression? = when (this) {
    is KtLambdaExpression, is KtNamedFunction -> this
    is KtParenthesizedExpression -> expression?.unwrapped()
    is KtLabeledExpression -> baseExpression?.unwrapped()
    is KtAnnotatedExpression -> baseExpression?.unwrapped()
    else -> null
}

context(_: KaSession)
internal fun collectThrowSites(file: KtFile, filter: ExceptionFilter): List<ThrowSite> {
    val collector = ThrowSiteCollector { collect(it, filter) }
    file.accept(collector)
    return collector.sites
}

/** Visits the code that runs, skipping imports, types, annotations and code nobody can call. */
private class ThrowSiteCollector(private val find: (KtElement) -> List<ThrowSite>) : KtTreeVisitorVoid() {
    val sites = ArrayList<ThrowSite>()

    override fun visitKtElement(element: KtElement) {
        ProgressManager.checkCanceled()
        sites += find(element)
        super.visitKtElement(element)
    }

    override fun visitDeclaration(declaration: KtDeclaration) {
        if (!declaration.isUncallable()) super.visitDeclaration(declaration)
    }

    override fun visitImportList(importList: KtImportList) = Unit
    override fun visitPackageDirective(directive: KtPackageDirective) = Unit
    override fun visitAnnotationEntry(annotationEntry: KtAnnotationEntry) = Unit
    override fun visitTypeReference(typeReference: KtTypeReference) = Unit

    /** `@Deprecated` with level ERROR or HIDDEN. */
    private fun KtDeclaration.isUncallable(): Boolean = annotationEntries.any { entry ->
        entry.shortName?.asString() == "Deprecated" && entry.valueArguments.any { argument ->
            argument.getArgumentExpression()?.text?.substringAfterLast('.') in setOf("ERROR", "HIDDEN")
        }
    }
}

context(_: KaSession)
private fun collect(element: KtElement, filter: ExceptionFilter): List<ThrowSite> = when (element) {
    is KtCallExpression -> {
        val call = element.resolveToCall()?.successfulFunctionCallOrNull()
        val variable = element.takeIf { call?.symbol?.callableId?.callableName?.asString() == "invoke" }?.calledVariable()
        if (variable != null) {
            listOf(ThrowSite(element, element.calleeExpression ?: element, "${variable.name}()", inferFrom = listOf(variable)))
        } else {
            listOfNotNull(call?.site(element, element.calleeExpression ?: element, filter))
        }
    }
    is KtBinaryExpression, is KtUnaryExpression -> operatorSites(element as KtOperationExpression, filter)
    is KtArrayAccessExpression -> {
        val call = element.resolveToCall()?.successfulFunctionCallOrNull()
        listOfNotNull(call?.takeUnless { element.isChangedInPlace() }?.site(element, element, filter))
    }
    is KtNameReferenceExpression -> propertySites(element, filter)
    is KtForExpression -> {
        val range = element.loopRange
        if (range == null) emptyList() else element.loopCalls().mapNotNull { it.site(element, range, filter) }
    }
    is KtDestructuringDeclarationEntry -> listOfNotNull(element.componentSymbol()?.site(element, element, filter))
    is KtWhenConditionInRange -> listOfNotNull(element.containsSymbol()?.site(element, element.operationReference, filter))
    is KtPropertyDelegate -> delegateSites(element, filter)
    is KtSuperTypeCallEntry -> listOfNotNull(element.constructorSymbol()?.site(element, element.calleeExpression, filter))
    is KtConstructorDelegationCall -> {
        val anchor = if (element.isImplicit) {
            (element.parent as? KtSecondaryConstructor)?.getConstructorKeyword()
        } else {
            element.calleeExpression
        }
        listOfNotNull(anchor?.let { element.constructorSymbol()?.site(element, it, filter) })
    }
    is KtThrowExpression -> element.thrownExpression?.results().orEmpty().mapNotNull { throwSite(element, it, filter) }
    is KtCallableReferenceExpression -> listOfNotNull(referenceSite(element, filter))
    else -> emptyList()
}

context(_: KaSession)
private fun operatorSites(element: KtOperationExpression, filter: ExceptionFilter): List<ThrowSite> {
    val operator = element.operationReference
    if (operator.getReferencedNameElementType() == KtTokens.EQ) return emptyList()
    val info = (element as KtElement).resolveToCall() ?: return emptyList()
    val calls = listOfNotNull(info.successfulFunctionCallOrNull()) +
        info.calls.flatMap { it.compoundAccessCalls() + listOfNotNull(it.compoundOperation()) }
    return calls.distinct().mapNotNull { it.site(element, operator, filter) }
}

context(_: KaSession)
private fun propertySites(name: KtNameReferenceExpression, filter: ExceptionFilter): List<ThrowSite> {
    val parent = name.parent
    if (parent is KtCallExpression && parent.calleeExpression == name) return emptyList()
    if (parent is KtCallableReferenceExpression && parent.callableReference == name) return emptyList()
    val info = name.resolveToCall() ?: return emptyList()
    val simple = info.successfulVariableAccessCall()
    val calls = if (simple != null) listOf(simple) else info.calls.mapNotNull { it.compoundVariable() }
    val outer = name.outermostTarget()
    val changed = outer.isChangedInPlace()
    return calls.flatMap { call ->
        val writes = changed || call.kind is KaVariableAccessCall.Kind.Write
        val reads = changed || !writes
        listOfNotNull(
            if (reads) call.symbol.readBy()?.site(name, name, filter, call.symbol) else null,
            if (writes) call.symbol.writtenBy()?.site(name, name, filter, call.symbol) else null,
        )
    }
}

/** The `a.b` in `a.b += 1`, given `b`. */
internal fun KtExpression.outermostTarget(): KtExpression {
    val parent = parent
    return if (parent is KtQualifiedExpression && parent.selectorExpression == this) parent else this
}

/** Read and then written by `+=`, `++` and the like. */
private fun KtExpression.isChangedInPlace(): Boolean = when (val parent = parent) {
    is KtBinaryExpression -> parent.left == this && parent.operationToken in KtTokens.AUGMENTED_ASSIGNMENTS
    is KtUnaryExpression -> parent.operationToken == KtTokens.PLUSPLUS || parent.operationToken == KtTokens.MINUSMINUS
    else -> false
}

context(_: KaSession)
private fun KaVariableSymbol.readBy(): KaCallableSymbol? = when (this) {
    is KaSyntheticJavaPropertySymbol -> javaGetterSymbol
    is KaPropertySymbol -> getter
    else -> null
}

context(_: KaSession)
private fun KaVariableSymbol.writtenBy(): KaCallableSymbol? = when (this) {
    is KaSyntheticJavaPropertySymbol -> javaSetterSymbol
    is KaPropertySymbol -> setter
    else -> null
}

context(_: KaSession)
private fun delegateSites(delegate: KtPropertyDelegate, filter: ExceptionFilter): List<ThrowSite> {
    val calls = delegate.delegateCalls() ?: return emptyList()
    val anchor = delegate.expression ?: return emptyList()
    // Creating the delegate happens in the initialiser. Reading and writing happen in the property.
    val property = delegate.parent as? KtProperty ?: return emptyList()
    return listOfNotNull(calls.onCreate?.site(delegate, anchor, filter)) +
        listOfNotNull(calls.onRead, calls.onWrite).mapNotNull { it.site(property, anchor, filter) }
}

context(_: KaSession)
private fun throwSite(element: KtThrowExpression, thrown: KtExpression, filter: ExceptionFilter): ThrowSite? {
    val type = thrown.expressionType?.asException()
    val caught = (thrown as? KtSimpleNameExpression)?.resolveToCall()?.successfulVariableAccessCall()?.symbol?.psi as? KtParameter
    if (caught != null && caught.isCatchParameter) {
        val clause = caught.getStrictParentOfType<KtCatchClause>() ?: return null
        return ThrowSite(element, element, callee = null, rethrown = Rethrown(clause, type, clause.checksBefore(thrown)))
    }
    if (type == null || !filter.reports(type, declared = false)) return null
    // In getOrElse { throw it } all we know is Throwable, and it could just as well be unchecked.
    if (type.isVague && !thrown.isConstructorCall()) return null
    return ThrowSite(element, element, callee = null, exceptions = listOf(type))
}

context(_: KaSession)
private fun KtExpression.isConstructorCall(): Boolean {
    val call = if (this is KtQualifiedExpression) selectorExpression else this
    return call?.resolveToCall()?.successfulFunctionCallOrNull()?.symbol is KaConstructorSymbol
}

/** Only as an argument. A stored reference throws nothing until somebody calls it. */
context(_: KaSession)
private fun referenceSite(element: KtCallableReferenceExpression, filter: ExceptionFilter): ThrowSite? {
    if (!element.isArgument()) return null
    val symbol = element.referencedSymbol() ?: return null
    val called = if (symbol is KaVariableSymbol) symbol.readBy() ?: return null else symbol
    return called.site(element, element.callableReference, filter, symbol, isReference = true)
}

context(_: KaSession)
private fun KaFunctionCall<*>.site(element: KtElement, anchor: PsiElement, filter: ExceptionFilter): ThrowSite? =
    symbol.site(element, anchor, filter, call = this)

context(_: KaSession)
private fun KaCallableSymbol.site(
    element: KtElement,
    anchor: PsiElement,
    filter: ExceptionFilter,
    named: KaCallableSymbol = this,
    call: KaCallableMemberCall<*, *>? = null,
    isReference: Boolean = false,
): ThrowSite? {
    val declared = declaredExceptions(this, element) { call?.typeArgument(it) }.filter { filter.reports(it, declared = true) }
    val source = inferredSource(named)?.takeIf { it.isInferred() }
    val inferred = listOfNotNull(source) + (source as? KtNamedFunction)?.defaultsUsedBy(call).orEmpty()
    if (declared.isEmpty() && inferred.isEmpty()) return null
    return ThrowSite(element, anchor, label(named), declared, inferred, isReference = isReference)
}

/** The parameters this call leaves out, whose default values therefore run. */
private fun KtNamedFunction.defaultsUsedBy(call: KaCallableMemberCall<*, *>?): List<KtParameter> {
    val given = (call as? KaFunctionCall<*> ?: return emptyList()).valueArgumentMapping.values.map { it.symbol.psi }
    return valueParameters.filter { it.hasDefaultValue() && it !in given }
}

/** The body behind this function or accessor. A delegated property stands for its delegate. */
context(_: KaSession)
private fun KaCallableSymbol.inferredSource(named: KaCallableSymbol): KtDeclaration? {
    val property = named.psi as? KtProperty
    return psi as? KtPropertyAccessor ?: property?.takeIf { it.hasDelegate() } ?: psi as? KtNamedFunction
}

private fun label(symbol: KaCallableSymbol): String {
    val name = symbol.callableId?.callableName?.asString()
        ?: (symbol.psi as? KtNamedDeclaration)?.name
        ?: (symbol as? KaConstructorSymbol)?.containingClassId?.shortClassName?.asString()
        ?: "call"
    return if (symbol is KaVariableSymbol) name else "$name()"
}
