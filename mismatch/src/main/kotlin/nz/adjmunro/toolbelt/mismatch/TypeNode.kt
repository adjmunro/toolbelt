package nz.adjmunro.toolbelt.mismatch

/**
 * A type, reduced to what a hint needs. The diff works on these instead of on the Analysis API's types, so it
 * can be tested without an IDE and its results can outlive an analysis session.
 */
sealed interface TypeNode {
    /** Marked with `?`. */
    val nullable: Boolean

    /** The type alias the code uses for this type. */
    val alias: ClassNode?
        get() = null
}

/**
 * Finds the supertype of a type that has the given class, or null. Only valid while the file is analysed.
 * All instances are equal, so that types compare by what they are and not by where they were read.
 */
class SuperTypes(val find: (ClassName) -> TypeNode?) {
    override fun equals(other: Any?): Boolean = other is SuperTypes
    override fun hashCode(): Int = 0

    companion object {
        val NONE = SuperTypes { null }
    }
}

data class ClassName(val packageName: String, val relativeName: String) {
    companion object {
        val ANY = ClassName("kotlin", "Any")
        val NOTHING = ClassName("kotlin", "Nothing")
    }
}

data class ClassNode(
    val name: ClassName,
    val arguments: List<Argument> = emptyList(),
    val parameters: List<Parameter> = emptyList(),
    override val nullable: Boolean = false,
    override val alias: ClassNode? = null,
    /** Shown instead of the name, for an anonymous object. */
    val label: String? = null,
    val superTypes: SuperTypes = SuperTypes.NONE,
) : TypeNode

data class FunctionNode(
    /** The function type's own class, such as `kotlin.Function1`. */
    val name: ClassName,
    /** `suspend`, `@Composable`. */
    val modifiers: Set<String> = emptySet(),
    val receiver: TypeNode? = null,
    val parameters: List<FunctionParameter> = emptyList(),
    val returnType: TypeNode,
    override val nullable: Boolean = false,
    override val alias: ClassNode? = null,
    val superTypes: SuperTypes = SuperTypes.NONE,
) : TypeNode {
    /** `A.(B) -> C` and `(A, B) -> C` are the same type to the compiler. */
    val allParameters: List<FunctionParameter>
        get() = listOfNotNull(receiver?.let { FunctionParameter(null, it) }) + parameters
}

data class FunctionParameter(val name: String?, val type: TypeNode)

data class TypeParameterNode(
    val name: String,
    /** The class or function that declares it. */
    val owner: String,
    /** Tells apart two parameters whose owners have the same name. */
    val identity: Any,
    override val nullable: Boolean = false,
    /** `T & Any`. */
    val definitelyNonNull: Boolean = false,
    /** An unmarked `T` can still hold null if its bound allows it. */
    val nullableBound: Boolean = true,
    val superTypes: SuperTypes = SuperTypes.NONE,
) : TypeNode {
    val canBeNull: Boolean get() = nullable || nullableBound && !definitelyNonNull
}

data class IntersectionNode(val parts: List<TypeNode>) : TypeNode {
    override val nullable: Boolean get() = parts.all { it.nullable }
}

/** A type from Java, where Kotlin does not know the nullability or, for collections, the mutability. */
data class FlexibleNode(val lower: TypeNode, val upper: TypeNode) : TypeNode {
    override val nullable: Boolean get() = false
}

/** What the compiler makes of `out Number` or `*` once it looks inside the value. */
data class CapturedNode(
    val argument: Argument,
    /** What a value of this type can be used as: `Any?` for most kinds of `*`. */
    val bound: TypeNode? = null,
) : TypeNode {
    override val nullable: Boolean get() = false
}

/** An unresolved type, or `dynamic`. It matches everything, so a hint never blames it. */
data object UnknownNode : TypeNode {
    override val nullable: Boolean get() = false
}

enum class Variance { INVARIANT, OUT, IN }

data class Parameter(val name: String, val variance: Variance = Variance.INVARIANT)

sealed interface Argument

data object Star : Argument

data class Projection(val type: TypeNode, val variance: Variance = Variance.INVARIANT) : Argument

fun TypeNode.withNullable(value: Boolean): TypeNode = when (this) {
    is ClassNode -> if (nullable == value) this else copy(nullable = value, alias = alias?.copy(nullable = value))
    is FunctionNode -> if (nullable == value) this else copy(nullable = value, alias = alias?.copy(nullable = value))
    is TypeParameterNode -> if (nullable == value) this else copy(nullable = value)
    is CapturedNode -> copy(bound = bound?.withNullable(value))
    else -> this
}

/** Whether any part of the type is unresolved. */
val TypeNode.hasUnknown: Boolean
    get() = any { it is UnknownNode }

/** Whether [test] holds for this type or a type inside it. Aliases are not searched. */
fun TypeNode.any(test: (TypeNode) -> Boolean): Boolean = test(this) || children().any { it.any(test) }

fun TypeNode.children(): List<TypeNode> = when (this) {
    is ClassNode -> arguments.mapNotNull { (it as? Projection)?.type }
    is FunctionNode -> allParameters.map { it.type } + returnType
    is IntersectionNode -> parts
    is FlexibleNode -> listOf(lower, upper)
    is CapturedNode -> listOfNotNull((argument as? Projection)?.type)
    is TypeParameterNode, UnknownNode -> emptyList()
}
