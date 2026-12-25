@file:OptIn(KaExperimentalApi::class)

package nz.adjmunro.toolbelt.exceptions

import com.intellij.psi.PsiElement
import com.intellij.psi.PsiType
import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.contracts.description.KaContractCallsInPlaceContractEffectDeclaration
import org.jetbrains.kotlin.analysis.api.javaInterop.asKaType
import org.jetbrains.kotlin.analysis.api.projectStructure.kaModule
import org.jetbrains.kotlin.analysis.api.resolution.KaCall
import org.jetbrains.kotlin.analysis.api.resolution.KaCallableMemberCall
import org.jetbrains.kotlin.analysis.api.resolution.KaCompoundArrayAccessCall
import org.jetbrains.kotlin.analysis.api.resolution.KaCompoundVariableAccessCall
import org.jetbrains.kotlin.analysis.api.resolution.KaFunctionCall
import org.jetbrains.kotlin.analysis.api.resolution.KaVariableAccessCall
import org.jetbrains.kotlin.analysis.api.resolution.resolveCall
import org.jetbrains.kotlin.analysis.api.resolution.resolveSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaValueParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.functionalInterfaceFunction
import org.jetbrains.kotlin.analysis.api.symbols.getExpectsForActual
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.expandedSymbol
import org.jetbrains.kotlin.analysis.api.types.lowerBoundIfFlexible
import org.jetbrains.kotlin.platform.konan.NativePlatform
import org.jetbrains.kotlin.psi.KtCallableReferenceExpression
import org.jetbrains.kotlin.psi.KtConstructorDelegationCall
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtDestructuringDeclarationEntry
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtForExpression
import org.jetbrains.kotlin.psi.KtPropertyDelegate
import org.jetbrains.kotlin.psi.KtSuperTypeCallEntry
import org.jetbrains.kotlin.psi.KtThisExpression
import org.jetbrains.kotlin.psi.KtWhenConditionInRange

// Every call to the experimental part of the Analysis API is in this file, because an IDE update may
// change it. Nothing else in the module opts in.

context(_: KaSession)
internal fun KaFunctionSymbol.contractRunsInPlace(parameter: KaValueParameterSymbol): Boolean =
    this is KaNamedFunctionSymbol && contractEffects.any {
        it is KaContractCallsInPlaceContractEffectDeclaration && it.valueParameterReference.symbol == parameter
    }

context(_: KaSession)
internal fun PsiType.toKotlinType(useSite: PsiElement): KaType? = asKaType(useSite)

/** `call` for a `Callable`. Null for anything but a functional interface. */
context(_: KaSession)
internal fun KaType.interfaceMethod(): KaNamedFunctionSymbol? = lowerBoundIfFlexible().expandedSymbol?.functionalInterfaceFunction

/**
 * The `expect` declarations this `actual` implements. Only for the project's own code: for a library function
 * the platform looks through the source jars, and throws if one has an `expect` of that name.
 */
context(_: KaSession)
internal fun KaCallableSymbol.expectedDeclarations(): List<KaCallableSymbol> {
    val declaration = psi as? KtDeclaration ?: return emptyList()
    if (declaration.containingKtFile.isCompiled) return emptyList()
    return getExpectsForActual().filterIsInstance<KaCallableSymbol>()
}

/** Every function a `for` loop calls behind the scenes. */
context(_: KaSession)
internal fun KtForExpression.loopCalls(): List<KaFunctionCall<*>> =
    resolveCall()?.let { listOf(it.iteratorCall, it.hasNextCall, it.nextCall) }.orEmpty()

internal class DelegateCalls(val onCreate: KaFunctionCall<*>?, val onRead: KaFunctionCall<*>, val onWrite: KaFunctionCall<*>?)

context(_: KaSession)
internal fun KtPropertyDelegate.delegateCalls(): DelegateCalls? =
    resolveCall()?.let { DelegateCalls(it.provideDelegateCall, it.valueGetterCall, it.valueSetterCall) }

context(_: KaSession)
internal fun KtDestructuringDeclarationEntry.componentSymbol(): KaCallableSymbol? = resolveSymbol()

context(_: KaSession)
internal fun KtWhenConditionInRange.containsSymbol(): KaCallableSymbol? = resolveSymbol()

context(_: KaSession)
internal fun KtSuperTypeCallEntry.constructorSymbol(): KaCallableSymbol? = resolveSymbol()

context(_: KaSession)
internal fun KtConstructorDelegationCall.constructorSymbol(): KaCallableSymbol? = resolveSymbol()

context(_: KaSession)
internal fun KtCallableReferenceExpression.referencedSymbol(): KaCallableSymbol? = resolveSymbol()

/** The lambda, function or class that `this` belongs to. */
context(_: KaSession)
internal fun KtThisExpression.owner(): PsiElement? = resolveSymbol()?.psi

/** What `a[0] += 1` and `a.b++` call, apart from the operator itself. */
internal fun KaCall.compoundAccessCalls(): List<KaFunctionCall<*>> = when (this) {
    is KaCompoundArrayAccessCall -> listOf(getterCall, setterCall)
    else -> emptyList()
}

internal fun KaCall.compoundVariable(): KaVariableAccessCall? = (this as? KaCompoundVariableAccessCall)?.variableCall

internal fun KaCall.compoundOperation(): KaFunctionCall<*>? = when (this) {
    is KaCompoundArrayAccessCall -> operationCall
    is KaCompoundVariableAccessCall -> operationCall
    else -> null
}

/** What this call puts in for the callee's type parameter [name]. */
internal fun KaCallableMemberCall<*, *>.typeArgument(name: String): KaType? =
    typeArgumentsMapping.entries.firstOrNull { it.key.name.asString() == name }?.value

context(_: KaSession)
internal fun targetsNative(element: KtElement): Boolean = element.kaModule.targetPlatform.any { it is NativePlatform }
