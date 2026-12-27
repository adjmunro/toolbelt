package nz.adjmunro.toolbelt.verticalmap

import com.intellij.psi.PsiElement
import com.intellij.psi.SmartPointerManager
import com.intellij.psi.SmartPsiElementPointer
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolOrigin
import org.jetbrains.kotlin.analysis.api.symbols.fakeOverrideOriginal
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaDefinitelyNotNullType
import org.jetbrains.kotlin.analysis.api.types.KaIntersectionType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.KaTypeArgumentWithVariance
import org.jetbrains.kotlin.analysis.api.types.KaTypeParameterType
import org.jetbrains.kotlin.analysis.api.types.KaTypeProjection
import org.jetbrains.kotlin.analysis.api.types.fullyExpandedType
import org.jetbrains.kotlin.analysis.api.types.lowerBoundIfFlexible
import org.jetbrains.kotlin.kdoc.psi.api.KDoc
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtAnnotated
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassInitializer
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtConstantExpression
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtEnumEntry
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtImportDirective
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.KtPackageDirective
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import org.jetbrains.kotlin.psi.KtSuperTypeCallEntry
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject
import org.jetbrains.kotlin.psi.psiUtil.parentsWithSelf
import org.jetbrains.kotlin.types.Variance

// Turns the syntax tree into facts. All of it needs a read action.

internal fun KtClassOrObject.toPlace(): Place {
    // To anyone who reads the map, a companion object is part of its class.
    val outer = (this as? KtObjectDeclaration)?.takeIf { it.isCompanion() }?.containingClassOrObject
    val shown = outer ?: this
    return Place(
        key = path(),
        name = shown.fqName?.asString() ?: shown.name.orEmpty(),
        shortName = name.orEmpty(),
        code = pointer(),
        isClass = true,
        isAbstract = this is KtClass && (isInterface() || isAbstractOrSealed()) || hasModifier(KtTokens.EXPECT_KEYWORD),
        isOpen = hasModifier(KtTokens.OPEN_KEYWORD),
        outer = outer?.toPlace(),
    )
}

private fun KtClassOrObject.isAbstractOrSealed() = hasModifier(KtTokens.ABSTRACT_KEYWORD) || hasModifier(KtTokens.SEALED_KEYWORD)

/** A function, property or constructor parameter outside other functions. A class stands for what runs when one is made. */
internal fun KtDeclaration.toMember(): Member? {
    val owner = ownerClass()
    if (this is KtClassOrObject) {
        return Member("${path()}#init", null, pointer(), toPlace(), isComposable = false, isAbstract = false, hasCode = initCode().isNotEmpty())
    }
    if (this !is KtNamedDeclaration) return null
    val key = path()
    return Member(
        key = key,
        name = name ?: return null,
        code = pointer(),
        writtenIn = owner?.toPlace() ?: Place(key, fqName?.asString() ?: name.orEmpty(), name.orEmpty(), pointer(), isClass = false, isAbstract = false),
        isComposable = isComposable(),
        isAbstract = this !is KtParameter && isWithoutBody() && (hasModifier(KtTokens.EXPECT_KEYWORD) || owner != null),
        hasCode = code().isNotEmpty(),
    )
}

private fun KtDeclaration.isWithoutBody() = when (this) {
    // The default value of a parameter is no body.
    is KtNamedFunction -> !hasBody()
    is KtProperty -> code().isEmpty() && (hasModifier(KtTokens.ABSTRACT_KEYWORD) || hasModifier(KtTokens.EXPECT_KEYWORD) ||
        (ownerClass() as? KtClass)?.isInterface() == true || ownerClass()?.hasModifier(KtTokens.EXPECT_KEYWORD) == true)
    else -> false
}

/** The class whose member this is. An entry of an enum counts as its enum. */
internal fun KtDeclaration.ownerClass(): KtClassOrObject? {
    val owner = containingClassOrObject ?: return null
    return if (owner is KtEnumEntry) owner.containingClassOrObject else owner
}

internal fun KtDeclaration.isComposable(): Boolean =
    hasAnnotation("Composable") || this is KtProperty && getter?.hasAnnotation("Composable") == true

/** By its short name. The library rules look for annotations wherever they are from. */
internal fun KtAnnotated.hasAnnotation(vararg names: String): Boolean = annotationEntries.any { it.shortName?.asString() in names }

internal fun <T : KtElement> T.pointer(): SmartPsiElementPointer<T> = SmartPointerManager.createPointer(this)

/**
 * The file, and the names and parameter types that lead to this in it. Unlike an offset, that stays the same when
 * somebody edits the file during the search.
 */
private fun KtDeclaration.path(): String {
    val own = when (this) {
        is KtNamedFunction -> "${receiverTypeReference?.text.orEmpty()}.$name(${valueParameters.joinToString { it.typeReference?.text.orEmpty() }})"
        is KtProperty -> "${receiverTypeReference?.text.orEmpty()}.$name"
        is KtNamedDeclaration -> name ?: "object"
        else -> ""
    }
    val outer = containingClassOrObject?.path() ?: containingKtFile.let { it.originalFile.virtualFile?.path ?: it.name }
    return "$outer#$own"
}

/** The code that runs when this is called or read. */
internal fun KtDeclaration.code(): List<KtElement> = when (this) {
    is KtNamedFunction -> listOfNotNull(bodyExpression) + valueParameters.mapNotNull { it.defaultValue }
    is KtProperty -> listOfNotNull(initializer?.takeUnless { it.isLiteral() }, delegateExpression, fieldDeclaration?.initializer) + accessors.mapNotNull { it.bodyExpression }
    is KtClassOrObject -> initCode()
    else -> emptyList()
}

/** Nothing leads on from `21` or `"loans"`. */
private fun KtExpression.isLiteral(): Boolean = this is KtConstantExpression || this is KtStringTemplateExpression && !hasInterpolation()

/** The value of a property only counts for whoever reads it, so it isn't in here. */
private fun KtClassOrObject.initCode(): List<KtElement> =
    declarations.filterIsInstance<KtClassInitializer>().mapNotNull { it.body } +
        superTypeListEntries.filter { it is KtSuperTypeCallEntry } +
        primaryConstructorParameters.mapNotNull { it.defaultValue } +
        secondaryConstructors.mapNotNull { it.bodyExpression }

/**
 * The function, property or class whose code [element] is part of. What is local to a function belongs to that function.
 * Null for an import, an annotation or a comment, which only mention things.
 */
internal fun codeAround(element: PsiElement): KtDeclaration? {
    for (parent in element.parentsWithSelf) when (parent) {
        is KtImportDirective, is KtPackageDirective, is KtAnnotationEntry, is KDoc -> return null
        is KtNamedFunction, is KtProperty -> if (!(parent as KtDeclaration).isInsideCode()) return parent
        is KtClassOrObject -> if (parent !is KtEnumEntry && !parent.isInsideCode()) return parent
    }
    return null
}

/** Local, or a member of something that is. */
internal fun KtDeclaration.isInsideCode(): Boolean = when (this) {
    is KtNamedFunction -> isLocal || containingClassOrObject?.isInsideCode() == true
    is KtProperty -> isLocal || containingClassOrObject?.isInsideCode() == true
    is KtObjectDeclaration -> isObjectLiteral() || isLocal
    is KtClassOrObject -> isLocal
    else -> false
}

/** `a.b` for the `b` in it, and anything else for itself. */
internal fun KtExpression.whole(): KtExpression {
    val parent = parent
    return if (parent is KtQualifiedExpression && parent.selectorExpression == this) parent else this
}

/** Compiled classes have a syntax tree too, but making one takes long, and only the project's own code has a place on the map. */
internal val KaClassSymbol.source: KtClassOrObject? get() = if (origin == KaSymbolOrigin.SOURCE) psi as? KtClassOrObject else null

/** As it was written, even if the type arguments of a class have changed its signature. */
context(_: KaSession)
internal val KaCallableSymbol.original: KaCallableSymbol get() = fakeOverrideOriginal

/** Where the project has it. For what a class hands on with `by`, that is the function of the interface. */
context(_: KaSession)
internal val KaCallableSymbol.source: KtDeclaration?
    get() = original.takeIf { it.origin == KaSymbolOrigin.SOURCE || it.origin == KaSymbolOrigin.DELEGATED }?.psi
        ?.let { it as? KtDeclaration }?.takeUnless { it.containingKtFile.isCompiled }

/** The class of the project that a value of this type is one of. */
context(_: KaSession)
internal fun KaType.sourceClass(): KtClassOrObject? = when (val type = lowerBoundIfFlexible().fullyExpandedType) {
    is KaClassType -> (type.symbol as? KaClassSymbol)?.source
    is KaTypeParameterType -> type.symbol.upperBounds.firstNotNullOfOrNull { it.sourceClass() }
    is KaDefinitelyNotNullType -> type.original.sourceClass()
    is KaIntersectionType -> type.conjuncts.firstNotNullOfOrNull { it.sourceClass() }
    else -> null
}

/** What it has between its angle brackets. Null for whatever a type parameter or a `*` leaves open. */
context(_: KaSession)
internal fun KaType.argumentNames(): List<String?> =
    (lowerBoundIfFlexible().fullyExpandedType as? KaClassType)?.typeArguments.orEmpty().map { it.fullName() }

context(_: KaSession)
private fun KaTypeProjection.fullName(): String? = (this as? KaTypeArgumentWithVariance)?.takeIf { it.variance == Variance.INVARIANT }?.type?.fullName()

/** With its type arguments. Null if any of them is open. */
context(_: KaSession)
internal fun KaType.fullName(): String? {
    val type = lowerBoundIfFlexible().fullyExpandedType as? KaClassType ?: return null
    val arguments = type.typeArguments.map { it.fullName() ?: return null }
    return type.classId.asSingleFqName().asString() + if (arguments.isEmpty()) "" else arguments.joinToString(prefix = "<", postfix = ">")
}

/** Its qualified name, for a library's class too. */
context(_: KaSession)
internal fun KaType.className(): String? = when (val type = lowerBoundIfFlexible().fullyExpandedType) {
    is KaClassType -> type.classId.asSingleFqName().asString()
    is KaTypeParameterType -> type.symbol.upperBounds.firstNotNullOfOrNull { it.className() }
    is KaDefinitelyNotNullType -> type.original.className()
    else -> null
}
