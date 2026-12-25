package nz.adjmunro.toolbelt.mismatch

/** A run of hint text in one colour. */
data class Segment(val text: String, val role: Role) {
    enum class Role {
        /** Words, and the parts of a type that match. */
        CONTEXT,
        EXPECTED,
        ACTUAL,
    }
}

val List<Segment>.plainText: String
    get() = joinToString("") { it.text }

/**
 * Writes a [Diff] in one of these forms:
 *
 * - `needs Int, got String`: the whole type differs.
 * - `Map<…, List<needs Int got Long>>`: one part differs. The rest is there only to say where. No comma, because
 *   a comma inside brackets starts the next argument.
 * - `needs Map<Int, String>, got Map<Long, Int>`: several parts differ, and spelling out both sides reads better
 *   than two differences inside one type.
 * - `needs non-null String`: only the nullability differs, so the name appears once.
 *
 * "needs" always comes first and is always what the code around the expression asks for.
 */
class HintText(private val maxLength: Int, private val nameParameters: Boolean) {

    fun write(diff: Diff): List<Segment> {
        val names = Names(diff)
        val tries = if (diff.leaves.size > 1) bothSides(diff, names) + firstOnly(diff, names) else inPlace(diff, names)
        var last = emptyList<Segment>()
        for (attempt in tries) {
            last = attempt
            if (attempt.length <= maxLength) return attempt.merged()
        }
        return cut(last).merged()
    }

    /**
     * From the fullest wording to the shortest. The outer types go first, since they only say where in the type
     * the difference is, and then the arguments of the types that differ.
     */
    private fun inPlace(diff: Diff, names: Names): Sequence<List<Segment>> = sequence {
        val full = TypeText(names)
        val plain = TypeText(names, expandAliases = false)
        yield(Writer(full, nameParameters).inPlace(diff, nested = false))
        yield(Writer(plain, nameParameters).inPlace(diff, nested = false))
        var inner = diff
        while (true) {
            inner = inner.next ?: break
            val text = Writer(plain, nameParameters).inPlace(inner, nested = false)
            yield(if (inner.next == null) text else listOf(context("…")) + text)
        }
        for (depth in 2 downTo 0) yield(Writer(TypeText(names, expandAliases = false, depth = depth), nameParameters).inPlace(inner, nested = false))
    }

    private fun bothSides(diff: Diff, names: Names): Sequence<List<Segment>> = sequence {
        for (text in listOf(TypeText(names), TypeText(names, expandAliases = false))) {
            // Every part keeps its place here, so names would only repeat what the order says.
            val writer = Writer(text, nameParameters = false)
            yield(
                buildList {
                    add(context("needs "))
                    addAll(writer.side(diff, Segment.Role.EXPECTED))
                    add(context(", got "))
                    addAll(writer.side(diff, Segment.Role.ACTUAL))
                },
            )
        }
    }

    private fun firstOnly(diff: Diff, names: Names): Sequence<List<Segment>> {
        val more = context(" +${diff.leaves.size - 1} more")
        return inPlace(diff.firstOnly(), names).map { it + more }
    }

    private val Diff.next: Diff?
        get() = when (this) {
            is InClass -> arguments.firstNotNullOfOrNull { it }
            is InFunction -> (parameters + returnType).firstNotNullOfOrNull { it }
            is Several -> parts.first()
            else -> null
        }

    private fun Diff.firstOnly(): Diff = when (this) {
        is InClass -> {
            val first = arguments.indexOfFirst { it != null }
            copy(arguments = arguments.mapIndexed { i, it -> it?.takeIf { i == first }?.firstOnly() })
        }
        is InFunction -> {
            val first = parameters.indexOfFirst { it != null }
            copy(
                parameters = parameters.mapIndexed { i, it -> it?.takeIf { i == first }?.firstOnly() },
                returnType = returnType?.takeIf { first < 0 }?.firstOnly(),
            )
        }
        is Several -> parts.first().firstOnly()
        else -> this
    }

    /** The names alone are too long. Both sides lose an equal share, and a common start goes before a different end. */
    private fun cut(segments: List<Segment>): List<Segment> {
        val sides = segments.filter { it.role != Segment.Role.CONTEXT }
        val room = (maxLength - segments.filter { it.role == Segment.Role.CONTEXT }.length).coerceAtLeast(2 * MIN_NAME)
        val shared = if (sides.size == 2) sides[0].text.commonPrefixWith(sides[1].text).length else 0
        var left = room
        val budgets = HashMap<Segment, Int>()
        sides.sortedBy { it.text.length }.forEachIndexed { i, side ->
            val budget = minOf(side.text.length, left / (sides.size - i))
            budgets[side] = budget
            left -= budget
        }
        val names = segments.map { segment ->
            val budget = budgets[segment] ?: segment.text.length
            when {
                segment.text.length <= budget -> segment
                shared >= budget - 1 -> segment.copy(text = "…" + segment.text.takeLast(budget - 1))
                else -> segment.copy(text = segment.text.take(budget - 1) + "…")
            }
        }
        if (names.length <= maxLength) return names
        // "needs non-null" and one very long name, or hardly any room. Whatever it is, it has to fit.
        return clip(names)
    }

    private fun clip(segments: List<Segment>): List<Segment> {
        var left = (maxLength - 1).coerceAtLeast(0)
        val kept = segments.map { segment -> segment.copy(text = segment.text.take(left)).also { left -= it.text.length } }
        val last = kept.indexOfLast { it.text.isNotEmpty() }
        return kept.mapIndexed { i, it -> if (i == last) it.copy(text = it.text + "…") else it }
    }

    private class Writer(private val types: TypeText, private val nameParameters: Boolean) {
        fun inPlace(diff: Diff, nested: Boolean): List<Segment> = when (diff) {
            is Different -> {
                val expected = types.argument(diff.expected)
                val actual = types.argument(diff.actual)
                buildList {
                    add(context("needs "))
                    add(Segment(expected, Segment.Role.EXPECTED))
                    add(context(if (nested) " got " else ", got "))
                    // Two classes with one full name, from two modules or two functions.
                    if (expected == actual) add(context("another "))
                    add(Segment(actual, Segment.Role.ACTUAL))
                }
            }
            is NullabilityDiffers -> listOf(
                context("needs "),
                Segment(if (diff.needsNullable) "nullable" else "non-null", Segment.Role.EXPECTED),
                context(" " + types.subject(diff)),
            )
            is ModifierDiffers -> listOf(
                context("needs "),
                Segment(if (diff.needed) diff.modifier else "non-${diff.modifier}", Segment.Role.EXPECTED),
                context(" function"),
            )
            is InClass -> arguments(diff) { inPlace(it, nested = true) }
            is InFunction -> function(diff, diff.expected) { inPlace(it, nested = true) }
            is Several -> inPlace(diff.parts.first(), nested)
        }

        /** The whole type as one side has it, with the parts that match left out. */
        fun side(diff: Diff, role: Segment.Role): List<Segment> {
            val expected = role == Segment.Role.EXPECTED
            return when (diff) {
                is Different -> listOf(Segment(types.argument(if (expected) diff.expected else diff.actual), role))
                is NullabilityDiffers -> listOf(
                    Segment(types.withoutArguments(if (expected) diff.expected else diff.actual), role),
                )
                is ModifierDiffers -> {
                    val function = if (expected) diff.expected else diff.actual
                    listOf(Segment(if (diff.modifier in function.modifiers) "${diff.modifier} " else "", role), context("function"))
                }
                is InClass -> arguments(diff) { side(it, role) }
                is InFunction -> function(diff, if (expected) diff.expected else diff.actual) { side(it, role) }
                is Several -> several(diff, role)
            }
        }

        /** The type's own differences go around the difference inside it: `suspend (Int) -> …`, `List<Int>?`. */
        private fun several(diff: Several, role: Segment.Role): List<Segment> {
            val expected = role == Segment.Role.EXPECTED
            val inside = diff.parts.firstOrNull { it is InClass || it is InFunction }
            val nullability = diff.parts.firstNotNullOfOrNull { it as? NullabilityDiffers }
            val modifiers = diff.parts.filterIsInstance<ModifierDiffers>()
            val marked = nullability != null && (if (expected) nullability.expected else nullability.actual).nullable
            val function = modifiers.firstOrNull()?.let { if (expected) it.expected else it.actual }
            return buildList {
                val wrap = marked && (inside is InFunction || function != null)
                if (wrap) add(context("("))
                for (modifier in modifiers) if (modifier.modifier in function!!.modifiers) add(Segment("${modifier.modifier} ", role))
                addAll(if (inside != null) side(inside, role) else listOf(context(types.elided(function!!))))
                if (wrap) add(context(")"))
                if (marked) add(Segment("?", role))
            }
        }

        private fun arguments(diff: InClass, write: (Diff) -> List<Segment>): List<Segment> = buildList {
            add(context(types.name(diff.expected) + "<"))
            val named = nameParameters && diff.expected.namesHelp
            var elided = false
            var first = true
            diff.arguments.forEachIndexed { i, argument ->
                // With a name on the part that matters, one "…" can stand for all its neighbours.
                if (argument == null && elided && named) return@forEachIndexed
                if (!first) add(context(", "))
                first = false
                elided = argument == null
                if (argument == null) add(context("…"))
                else {
                    val name = diff.expected.parameters.getOrNull(i)?.name
                    if (named && name != null) add(context("$name: "))
                    addAll(write(argument))
                }
            }
            add(context(">"))
        }

        private fun function(diff: InFunction, shape: FunctionNode, write: (Diff) -> List<Segment>): List<Segment> = buildList {
            val hasReceiver = shape.receiver != null
            val all = shape.allParameters
            diff.parameters.forEachIndexed { i, parameter ->
                if (hasReceiver && i == 0) {
                    if (parameter == null) add(context("…"))
                    else {
                        val text = write(parameter)
                        val wrap = text.size > 1
                        if (wrap) add(context("("))
                        addAll(text)
                        if (wrap) add(context(")"))
                    }
                    add(context(".("))
                    return@forEachIndexed
                }
                if (i == 0) add(context("("))
                if (i > (if (hasReceiver) 1 else 0)) add(context(", "))
                if (parameter == null) add(context("…"))
                else {
                    val name = all[i].name ?: diff.actual.allParameters.getOrNull(i)?.name
                    if (nameParameters && name != null) add(context("$name: "))
                    addAll(write(parameter))
                }
            }
            if (diff.parameters.isEmpty()) add(context("("))
            add(context(") -> "))
            if (diff.returnType == null) add(context("…")) else addAll(write(diff.returnType))
        }
    }

    private fun List<Segment>.merged(): List<Segment> = filter { it.text.isNotEmpty() }.fold(emptyList()) { done, next ->
        val last = done.lastOrNull()
        if (last?.role == next.role) done.dropLast(1) + last.copy(text = last.text + next.text) else done + next
    }

    private val List<Segment>.length: Int get() = sumOf { it.text.length }

    companion object {
        private const val MIN_NAME = 6
    }
}

internal fun context(text: String) = Segment(text, Segment.Role.CONTEXT)

/** Everyone knows what `E` is in a `List` and which side of a `Map` is the key, so the names would be noise. */
private val ClassNode.namesHelp: Boolean
    get() = name.packageName !in setOf("kotlin.collections", "kotlin.sequences", "java.util") && name.relativeName != "Array"

/** Writes one type in full, or down to [depth] levels of arguments. */
class TypeText(
    private val names: Names,
    private val expandAliases: Boolean = true,
    private val depth: Int = Int.MAX_VALUE,
    /** For the tooltip: parameter names, and `!` on types from Java. */
    private val exact: Boolean = false,
) {
    fun argument(argument: Argument): String = when (argument) {
        Star -> "*"
        is Projection -> projection(argument, 0, expandAliases)
    }

    /** The type of a value, so a captured type is written as what the value can be used as. */
    fun type(type: TypeNode): String = write((type as? CapturedNode)?.bound ?: type, 0, expandAliases)

    fun name(type: ClassNode): String = type.label ?: names.short(type)

    /** What to call the type in "needs non-null …". */
    fun subject(diff: NullabilityDiffers): String {
        // "needs non-null T" says more than "needs non-null Any".
        val type = if (diff.actual is TypeParameterNode) diff.actual else diff.expected
        return if (type is FunctionNode && type.alias == null) "function" else withoutArguments(type).removeSuffix("?").removeSuffix(" & Any")
    }

    fun withoutArguments(type: TypeNode): String {
        val mark = if (type.nullable) "?" else ""
        val alias = type.alias
        return when {
            alias != null -> name(alias) + mark
            type is ClassNode -> name(type) + mark
            type is FunctionNode && type.nullable -> "(${elided(type)})?"
            type is FunctionNode -> elided(type)
            else -> write(type, 0, false)
        }
    }

    /** `(…) -> …` */
    fun elided(type: FunctionNode): String =
        (if (type.receiver != null) "….(" else "(") + type.parameters.joinToString { "…" } + ") -> …"

    private fun write(type: TypeNode, level: Int, expand: Boolean): String {
        val alias = type.alias
        if (alias != null) {
            val short = className(alias, level)
            if (!expand) return short
            return "$short (= ${unaliased(type.withNullable(false), level)})"
        }
        return unaliased(type, level)
    }

    private fun unaliased(type: TypeNode, level: Int): String = when (type) {
        is ClassNode -> className(type, level)
        is FunctionNode -> function(type, level)
        is TypeParameterNode -> names.short(type) + if (type.definitelyNonNull) " & Any" else mark(type)
        is IntersectionNode -> type.parts.joinToString(" & ") { write(it, level, false) }
        is FlexibleNode -> flexible(type, level)
        is CapturedNode -> when (val argument = type.argument) {
            Star -> "*"
            is Projection -> projection(argument, level, false)
        }
        UnknownNode -> "???"
    }

    private fun className(type: ClassNode, level: Int): String {
        val arguments = when {
            type.arguments.isEmpty() -> ""
            level >= depth -> "<…>"
            else -> type.arguments.joinToString(prefix = "<", postfix = ">") {
                if (it is Projection) projection(it, level + 1, false) else "*"
            }
        }
        return name(type) + arguments + mark(type)
    }

    private fun function(type: FunctionNode, level: Int): String {
        val text = if (level >= depth) elided(type) else buildString {
            type.receiver?.let {
                val receiver = write(it, level + 1, false)
                append(if (it is FunctionNode && it.alias == null) "($receiver)." else "$receiver.")
            }
            type.parameters.joinTo(this, prefix = "(", postfix = ")") {
                (if (exact && it.name != null) "${it.name}: " else "") + write(it.type, level + 1, false)
            }
            append(" -> ").append(write(type.returnType, level + 1, false))
        }
        val whole = type.modifiers.joinToString("") { "$it " } + text
        return if (type.nullable) "($whole)?" else whole
    }

    private fun flexible(type: FlexibleNode, level: Int): String {
        val upper = write(type.upper.withNullable(false), level, false)
        if (!exact) return upper
        val lower = write(type.lower, level, false)
        val mark = if (type.upper.nullable) "!" else ""
        return when {
            lower == upper -> upper + mark
            // The compiler's own way of writing `MutableList<T>` or `List<T>`.
            lower == "Mutable$upper" -> "(Mutable)$upper$mark"
            else -> "$lower..$upper"
        }
    }

    private fun projection(argument: Projection, level: Int, expand: Boolean): String {
        val prefix = when (argument.variance) {
            Variance.INVARIANT -> ""
            Variance.OUT -> "out "
            Variance.IN -> "in "
        }
        return prefix + write(argument.type, level, expand)
    }

    private fun mark(type: TypeNode): String = if (type.nullable) "?" else ""
}

/** Short names for all the types in a hint, with just enough of the package where two of them share a name. */
class Names private constructor(types: List<TypeNode>) {
    constructor(diff: Diff) : this(diff.types)
    constructor(expected: TypeNode, actual: TypeNode) : this(listOf(expected, actual))

    private val classes = HashMap<String, MutableSet<ClassName>>()
    private val typeParameters = HashMap<String, MutableSet<Any>>()

    init {
        types.forEach(::collect)
    }

    private fun collect(type: TypeNode) {
        if (type is ClassNode && type.label == null) classes.getOrPut(type.name.relativeName, ::HashSet) += type.name
        if (type is TypeParameterNode) typeParameters.getOrPut(type.name, ::HashSet) += type.identity
        type.alias?.let(::collect)
        type.children().forEach(::collect)
    }

    fun short(type: ClassNode): String {
        val name = type.name
        val others = classes[name.relativeName].orEmpty() - name
        if (others.isEmpty() || type.alias != null) return name.relativeName
        val own = name.packageName.split('.').filter { it.isNotEmpty() }
        for (count in 1..own.size) {
            val suffix = own.takeLast(count)
            if (others.none { it.packageName.split('.').takeLast(count) == suffix }) return (suffix + name.relativeName).joinToString(".")
        }
        return (own + name.relativeName).joinToString(".")
    }

    fun short(type: TypeParameterNode): String {
        val clash = typeParameters[type.name].orEmpty().size > 1 || type.name in classes
        return if (clash && type.owner.isNotEmpty()) "${type.name} of ${type.owner}" else type.name
    }
}

/** Every type a hint may name: the ones that differ, and the ones around them. */
private val Diff.types: List<TypeNode>
    get() = when (this) {
        is Different -> listOfNotNull((expected as? Projection)?.type, (actual as? Projection)?.type)
        is NullabilityDiffers -> listOf(expected, actual)
        is ModifierDiffers -> emptyList()
        is InClass -> listOf(expected.copy(arguments = emptyList(), alias = null)) + arguments.flatMap { it?.types.orEmpty() }
        is InFunction -> (parameters + returnType).flatMap { it?.types.orEmpty() }
        is Several -> parts.flatMap { it.types }
    }
