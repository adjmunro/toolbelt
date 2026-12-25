package nz.adjmunro.toolbelt.mismatch

import com.intellij.openapi.progress.ProgressManager

/** What is wrong with the actual type, as a tree that follows the shape of the expected one. */
sealed interface Diff

/** The two sides have nothing useful in common. */
data class Different(val expected: Argument, val actual: Argument) : Diff

/** The same type, but only one side may be null. */
data class NullabilityDiffers(val expected: TypeNode, val actual: TypeNode, val needsNullable: Boolean) : Diff

/** Both are function types, and only one is `suspend` or `@Composable`. */
data class ModifierDiffers(val expected: FunctionNode, val actual: FunctionNode, val modifier: String) : Diff {
    val needed: Boolean get() = modifier in expected.modifiers
}

/** The same class, with a difference in at least one argument. A null argument is a match. */
data class InClass(val expected: ClassNode, val actual: ClassNode, val arguments: List<Diff?>) : Diff

/** The same kind of function. Null entries are matches. A receiver counts as the first parameter. */
data class InFunction(
    val expected: FunctionNode,
    val actual: FunctionNode,
    val parameters: List<Diff?>,
    val returnType: Diff?,
) : Diff

/** Several differences on the same type, such as an argument and the type's own nullability. */
data class Several(val parts: List<Diff>) : Diff

/** The differences that contain no others, left to right. */
val Diff.leaves: List<Diff>
    get() = when (this) {
        is Different, is NullabilityDiffers, is ModifierDiffers -> listOf(this)
        is InClass -> arguments.flatMap { it?.leaves.orEmpty() }
        is InFunction -> (parameters + returnType).flatMap { it?.leaves.orEmpty() }
        is Several -> parts.flatMap { it.leaves }
    }

const val SUSPEND = "suspend"
const val COMPOSABLE = "@Composable"

/** Where a type stands, which decides what may replace it. */
enum class Position {
    /** The actual type must be a subtype of the expected one. */
    PRODUCES,

    /** The other way round, as for a function's parameters. */
    CONSUMES,

    /** Both must be the same, as for a `MutableList`'s argument. */
    EXACT;

    /** The position of an argument declared with [variance] inside a type at this position. */
    fun inside(variance: Variance): Position = when {
        this == EXACT || variance == Variance.INVARIANT -> EXACT
        variance == Variance.OUT -> this
        this == PRODUCES -> CONSUMES
        else -> PRODUCES
    }
}

/**
 * Finds the smallest differences that explain why [actual] can't be used where [expected] is needed. Null means
 * it found none, because the types match or because the part that differs is unresolved.
 */
fun diffTypes(expected: TypeNode, actual: TypeNode, position: Position = Position.PRODUCES): Diff? =
    TypeDiffer().diffTypes(expected, actual, position)

/** Compares two types. Use a new one each time. */
class TypeDiffer {
    /**
     * A type from Java is a pair of bounds, and so is each of its arguments. Without this, every level of nesting
     * would compare everything below it up to 16 times.
     */
    private val known = HashMap<Triple<TypeNode, TypeNode, Position>, Diff?>()

    /** How many pairs of types it took. */
    var comparisons = 0
        private set

    /** See the function of the same name. */
    fun diffTypes(expected: TypeNode, actual: TypeNode, position: Position): Diff? {
        val diff = diff(expected, actual, position)
        // A plain function can be passed where a suspend one is expected, so its missing modifier isn't the fault.
        if (diff is Several && position == Position.PRODUCES) {
            val real = diff.parts.filterNot { it is ModifierDiffers && it.needed && it.modifier == SUSPEND }
            if (real.isNotEmpty()) return severalOf(real)
        }
        return diff
    }

    private fun diff(expected: TypeNode, actual: TypeNode, position: Position): Diff? {
        val key = Triple(expected, actual, position)
        if (key in known) return known[key]
        ProgressManager.checkCanceled()
        comparisons++
        return compare(expected, actual, position).also { known[key] = it }
    }

    private fun compare(expected: TypeNode, actual: TypeNode, position: Position): Diff? = when {
        expected is UnknownNode || actual is UnknownNode -> null
        expected is FlexibleNode -> diffFlexible(expected) { diff(it, actual, position) }
        actual is FlexibleNode -> diffFlexible(actual) { diff(expected, it, position) }
        expected is CapturedNode || actual is CapturedNode -> diffCaptured(expected, actual, position)
        expected is IntersectionNode || actual is IntersectionNode -> diffIntersection(expected, actual, position)
        else -> severalOf(listOfNotNull(diffShape(expected, actual, position), diffNullability(expected, actual, position)))
    }

    /** Either bound will do. If neither fits, the upper bound reads best: `List` rather than `MutableList`. */
    private fun diffFlexible(type: FlexibleNode, diff: (TypeNode) -> Diff?): Diff? {
        if (diff(type.lower) == null || diff(type.upper) == null) return null
        return diff(type.upper.withNullable(false)) ?: diff(type.lower)
    }

    private fun diffCaptured(expected: TypeNode, actual: TypeNode, position: Position): Diff? {
        val argument = (actual as? CapturedNode)?.argument
        if (position == Position.PRODUCES && argument is Projection && argument.variance == Variance.OUT && expected !is CapturedNode) {
            return diff(expected, argument.type, position)
        }
        if (expected is CapturedNode && expected.argument == argument) return null
        // Nobody declares a value of type `*`. What the code can use it as is its bound.
        val bound = (actual as? CapturedNode)?.bound
        if (position == Position.PRODUCES && bound != null && expected !is CapturedNode) return diff(expected, bound, position)
        return different(expected, actual)
    }

    private fun diffIntersection(expected: TypeNode, actual: TypeNode, position: Position): Diff? {
        if (expected == actual) return null
        // One side only needs one part to fit. The other needs all of them to.
        if (position == Position.PRODUCES && expected is IntersectionNode) {
            return expected.parts.firstNotNullOfOrNull { diff(it, actual, position) }
        }
        if (position == Position.CONSUMES && actual is IntersectionNode) {
            return actual.parts.firstNotNullOfOrNull { diff(expected, it, position) }
        }
        val diffs = when {
            position == Position.PRODUCES && actual is IntersectionNode -> actual.parts.map { diff(expected, it, position) }
            position == Position.CONSUMES && expected is IntersectionNode -> expected.parts.map { diff(it, actual, position) }
            else -> return different(expected, actual)
        }
        if (null in diffs) return null
        return diffs.firstOrNull { it !is Different } ?: different(expected, actual)
    }

    private fun diffNullability(expected: TypeNode, actual: TypeNode, position: Position): Diff? {
        val expectedNull = expected.canBeNull
        val actualNull = actual.canBeNull
        val same = expected is TypeParameterNode && actual is TypeParameterNode && expected.identity == actual.identity
        val (needsNull, wrong) = when (position) {
            Position.PRODUCES -> false to (actualNull && !expectedNull)
            Position.CONSUMES -> true to (expectedNull && !actualNull)
            Position.EXACT -> expectedNull to (expectedNull != actualNull)
        }
        // `T` against `T?`: both can be null, but only one always can.
        val marked = same && when (position) {
            Position.PRODUCES -> actual.nullable && !expected.nullable
            Position.CONSUMES -> expected.nullable && !actual.nullable
            Position.EXACT -> expected.nullable != actual.nullable
        }
        if (!wrong && !marked) return null
        return NullabilityDiffers(expected, actual, needsNullable = if (wrong) needsNull else expected.nullable)
    }

    /** Compares everything but the outermost `?`. */
    private fun diffShape(expected: TypeNode, actual: TypeNode, position: Position): Diff? {
        if (expected is TypeParameterNode && actual is TypeParameterNode && expected.identity == actual.identity) return null
        val sub = if (position == Position.CONSUMES) expected else actual
        val sup = if (position == Position.CONSUMES) actual else expected
        if (position != Position.EXACT) {
            if (sub.className == ClassName.NOTHING || sup.className == ClassName.ANY) return null
            val target = sup.className
            if (target != null && target != sub.className && !(sub is FunctionNode && sup is FunctionNode)) {
                // `ArrayList<String>` against `List<Int>`: compare the `List<String>` it is with the expected type.
                val mapped = sub.superType(target) ?: return different(expected, actual)
                return if (position == Position.CONSUMES) diffSameClass(mapped, actual, position) else diffSameClass(expected, mapped, position)
            }
        }
        return diffSameClass(expected, actual, position)
    }

    private fun diffSameClass(expected: TypeNode, actual: TypeNode, position: Position): Diff? = when {
        expected is ClassNode && actual is ClassNode && expected.name == actual.name && expected.label == actual.label ->
            diffArguments(expected, actual, position)
        expected is FunctionNode && actual is FunctionNode && expected.allParameters.size == actual.allParameters.size ->
            diffFunctions(expected, actual, position)
        else -> different(expected, actual)
    }

    private fun diffArguments(expected: ClassNode, actual: ClassNode, position: Position): Diff? {
        if (expected.arguments.size != actual.arguments.size) return different(expected, actual)
        val diffs = expected.arguments.indices.map { i ->
            val declared = expected.parameters.getOrNull(i)?.variance ?: Variance.INVARIANT
            diffArgument(expected.arguments[i], actual.arguments[i], declared, position)
        }
        return if (diffs.all { it == null }) null else InClass(expected, actual, diffs)
    }

    private fun diffArgument(expected: Argument, actual: Argument, declared: Variance, position: Position): Diff? {
        if (expected == actual) return null
        if (position == Position.EXACT) {
            if (expected !is Projection || actual !is Projection || expected.variance != actual.variance) return different(expected, actual)
            return diff(expected.type, actual.type, Position.EXACT)
        }
        val sub = if (position == Position.CONSUMES) expected else actual
        val sup = if (position == Position.CONSUMES) actual else expected
        if (sup !is Projection) return null
        if (sub !is Projection) return different(expected, actual)
        val needed = sup.variance.or(declared)
        val found = sub.variance.or(declared)
        // `MutableList<out Number>` can't stand in for `MutableList<Number>`, though the types inside are the same.
        if (found != needed && found != Variance.INVARIANT) return different(expected, actual)
        return diff((expected as Projection).type, (actual as Projection).type, position.inside(needed))
    }

    private fun diffFunctions(expected: FunctionNode, actual: FunctionNode, position: Position): Diff? {
        val parameters = expected.allParameters.zip(actual.allParameters) { e, a -> diff(e.type, a.type, position.inside(Variance.IN)) }
        val returnType = diff(expected.returnType, actual.returnType, position)
        val inside = if (returnType == null && parameters.all { it == null }) null else InFunction(expected, actual, parameters, returnType)
        val modifiers = ((expected.modifiers - actual.modifiers) + (actual.modifiers - expected.modifiers))
            .map { ModifierDiffers(expected, actual, it) }
        return severalOf(modifiers + listOfNotNull(inside))
    }
}

private val TypeNode.canBeNull: Boolean
    get() = if (this is TypeParameterNode) canBeNull else nullable

private fun Variance.or(declared: Variance): Variance = if (this == Variance.INVARIANT) declared else this

private val TypeNode.className: ClassName?
    get() = when (this) {
        is ClassNode -> name
        is FunctionNode -> name
        else -> null
    }

private fun TypeNode.superType(name: ClassName): TypeNode? = when (this) {
    is ClassNode -> superTypes.find(name)
    is FunctionNode -> superTypes.find(name)
    is TypeParameterNode -> superTypes.find(name)
    else -> null
}

private fun severalOf(parts: List<Diff>): Diff? {
    // "needs Int, got String?" already says everything about the type.
    val flat = parts.flatMap { if (it is Several) it.parts else listOf(it) }
    return flat.firstOrNull { it is Different } ?: if (flat.size > 1) Several(flat) else flat.singleOrNull()
}

private fun different(expected: TypeNode, actual: TypeNode): Diff? = different(Projection(expected), Projection(actual))

private fun different(expected: Argument, actual: Argument): Diff? =
    if (expected.hasUnknown || actual.hasUnknown) null else Different(expected, actual)

private val Argument.hasUnknown: Boolean
    get() = this is Projection && type.hasUnknown
