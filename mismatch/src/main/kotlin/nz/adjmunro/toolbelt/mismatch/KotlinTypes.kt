package nz.adjmunro.toolbelt.mismatch

import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.symbols.KaAnonymousObjectSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassLikeSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassifierSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaTypeAliasSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaTypeParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.markers.KaNamedSymbol
import org.jetbrains.kotlin.analysis.api.types.KaCapturedType
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaDefinitelyNotNullType
import org.jetbrains.kotlin.analysis.api.types.KaFlexibleType
import org.jetbrains.kotlin.analysis.api.types.KaFunctionType
import org.jetbrains.kotlin.analysis.api.types.KaIntersectionType
import org.jetbrains.kotlin.analysis.api.types.KaStarTypeProjection
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.KaTypeArgumentWithVariance
import org.jetbrains.kotlin.analysis.api.types.KaTypeParameterType
import org.jetbrains.kotlin.analysis.api.types.KaTypeProjection
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.types.Variance as KotlinVariance

/** Copies an Analysis API type. Call it, and use [SuperTypes], inside `analyze` only. */
@OptIn(KaExperimentalApi::class)
fun KaSession.toNode(type: KaType): TypeNode = when (type) {
    is KaFunctionType -> functionNode(type)
    is KaClassType -> classNode(type)
    is KaTypeParameterType -> TypeParameterNode(
        name = type.name.asString(),
        owner = ownerName(type.symbol),
        identity = type.symbol,
        nullable = type.isMarkedNullable,
        nullableBound = type.symbol.upperBounds.let { bounds -> bounds.isEmpty() || bounds.all { it.isNullable } },
        superTypes = superTypes(type),
    )
    is KaDefinitelyNotNullType -> when (val original = toNode(type.original)) {
        is TypeParameterNode -> original.copy(nullable = false, definitelyNonNull = true)
        else -> original.withNullable(false)
    }
    is KaFlexibleType -> FlexibleNode(toNode(type.lowerBound), toNode(type.upperBound))
    is KaIntersectionType -> IntersectionNode(type.conjuncts.map { toNode(it) })
    is KaCapturedType -> CapturedNode(
        argument(type.projection),
        // Without captured types inside it, so this ends even for `Enum<*>`, whose bound mentions itself.
        bound = type.approximateToDenotableSupertype(true)?.takeIf { it !is KaCapturedType }?.let { toNode(it) },
    )
    // Error types, `dynamic`, and whatever a later version adds.
    else -> UnknownNode
}

@OptIn(KaExperimentalApi::class)
private fun KaSession.functionNode(type: KaFunctionType): FunctionNode {
    val composable = type.classId.relativeClassName.asString().startsWith("Composable") ||
        type.annotations.any { it.classId == COMPOSABLE_ID }
    return FunctionNode(
        name = type.classId.toName(),
        modifiers = setOfNotNull(COMPOSABLE.takeIf { composable }, SUSPEND.takeIf { type.isSuspend }),
        receiver = type.receiverType?.let { toNode(it) },
        parameters = type.parameters.map { FunctionParameter(it.name?.asString(), toNode(it.type)) },
        returnType = toNode(type.returnType),
        nullable = type.isMarkedNullable,
        alias = alias(type),
        superTypes = superTypes(type),
    )
}

@OptIn(KaExperimentalApi::class)
private fun KaSession.classNode(type: KaClassType): ClassNode {
    // An inner class carries its outer class's arguments too.
    val arguments = type.qualifiers.flatMap { it.typeArguments }
    val parameters = type.qualifiers.flatMap { qualifier ->
        parametersOf(qualifier.symbol).map { Parameter(it.name.asString(), it.variance.toVariance()) }.take(qualifier.typeArguments.size)
    }
    return ClassNode(
        name = type.classId.toName(),
        arguments = arguments.map { argument(it) },
        parameters = parameters,
        nullable = type.isMarkedNullable,
        alias = alias(type),
        label = (type.symbol as? KaAnonymousObjectSymbol)?.let { objectLabel(it) },
        superTypes = superTypes(type),
    )
}

/** The `typeParameters` that every declaration has in 2026.2 is gone in 2026.3. The ones on these classes are in both. */
private fun parametersOf(symbol: KaClassifierSymbol): List<KaTypeParameterSymbol> = when (symbol) {
    is KaNamedClassSymbol -> symbol.typeParameters
    is KaTypeAliasSymbol -> symbol.typeParameters
    else -> emptyList()
}

/** `kotlin.collections.ArrayList` is an alias of `java.util.ArrayList`. Nobody needs to know, so that kind is left out. */
@OptIn(KaExperimentalApi::class)
private fun KaSession.alias(type: KaClassType): ClassNode? = type.abbreviation
    ?.takeIf { it.classId.relativeClassName != type.classId.relativeClassName }
    ?.let { classNode(it) }

private fun KaSession.superTypes(type: KaType) = SuperTypes { name ->
    type.allSupertypes(false).filterIsInstance<KaClassType>().firstOrNull { it.classId.toName() == name }?.let { toNode(it) }
}

private fun KaSession.argument(projection: KaTypeProjection): Argument = when (projection) {
    is KaStarTypeProjection -> Star
    is KaTypeArgumentWithVariance -> Projection(toNode(projection.type), projection.variance.toVariance())
}

private fun objectLabel(symbol: KaAnonymousObjectSymbol): String {
    val superTypes = symbol.superTypes.mapNotNull { (it as? KaClassType)?.classId?.relativeClassName?.asString() } - "Any"
    return if (superTypes.isEmpty()) "object" else superTypes.joinToString(prefix = "object : ")
}

private fun KaSession.ownerName(symbol: KaTypeParameterSymbol): String = when (val owner = symbol.containingDeclaration) {
    is KaClassLikeSymbol -> owner.classId?.relativeClassName?.asString().orEmpty()
    is KaNamedSymbol -> owner.name.asString()
    else -> ""
}

/** A local class has the made-up package `<local>`. */
private fun ClassId.toName() =
    ClassName(packageFqName.asString().takeUnless { it.startsWith("<") }.orEmpty(), relativeClassName.asString())

private fun KotlinVariance.toVariance(): Variance = when (this) {
    KotlinVariance.INVARIANT -> Variance.INVARIANT
    KotlinVariance.IN_VARIANCE -> Variance.IN
    KotlinVariance.OUT_VARIANCE -> Variance.OUT
}

private val COMPOSABLE_ID = ClassId.fromString("androidx/compose/runtime/Composable")
