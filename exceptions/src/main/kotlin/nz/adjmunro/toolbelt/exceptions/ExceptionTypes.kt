package nz.adjmunro.toolbelt.exceptions

import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.allSupertypes
import org.jetbrains.kotlin.analysis.api.types.expandedSymbol
import org.jetbrains.kotlin.analysis.api.types.fullyExpandedType
import org.jetbrains.kotlin.analysis.api.types.isSubtypeOf
import org.jetbrains.kotlin.analysis.api.types.lowerBoundIfFlexible
import org.jetbrains.kotlin.name.ClassId

internal val THROWABLE = ClassId.fromString("kotlin/Throwable")
internal val CANCELLATION = ClassId.fromString("kotlin/coroutines/cancellation/CancellationException")

// The kotlin names matter in common code, where the java ones do not exist.
private val UNCHECKED = listOf("java/lang/RuntimeException", "java/lang/Error", "kotlin/RuntimeException", "kotlin/Error")
    .map(ClassId::fromString)
private val CANCELLATIONS = listOf(ClassId.fromString("java/util/concurrent/CancellationException"), CANCELLATION)

/** An exception class. Valid only inside the `analyze` block that made it. */
internal class ExceptionType(val type: KaType, private val symbol: KaClassSymbol, val classId: ClassId) {
    val shortName: String get() = classId.relativeClassName.asString()
    val fqName: String get() = classId.asSingleFqName().asString()

    override fun equals(other: Any?) = other is ExceptionType && symbol == other.symbol
    override fun hashCode() = symbol.hashCode()
}

/** Null when this isn't a class we can name, such as a type parameter. We stay quiet about those. */
context(_: KaSession)
internal fun KaType.asException(): ExceptionType? {
    val expanded = lowerBoundIfFlexible().fullyExpandedType
    val symbol = expanded.expandedSymbol ?: return null
    val classId = symbol.classId ?: return null
    if (classId.asString() == "kotlin/Nothing" || !expanded.isSubtypeOf(THROWABLE)) return null
    return ExceptionType(expanded, symbol, classId)
}

context(_: KaSession)
internal fun ExceptionType.isSubtypeOf(other: ExceptionType): Boolean = this == other || type.isSubtypeOf(other.type)

context(_: KaSession)
internal fun ExceptionType.isSubtypeOf(other: ClassId): Boolean = classId == other || type.isSubtypeOf(other)

context(_: KaSession)
internal fun ExceptionType.isCancellation(): Boolean = CANCELLATIONS.any { isSubtypeOf(it) }

context(_: KaSession)
internal fun ExceptionType.isUnchecked(): Boolean = UNCHECKED.any { isSubtypeOf(it) }

/** `Exception` or `Throwable` itself, which may turn out to be anything, checked or not. */
internal val ExceptionType.isVague: Boolean
    get() = classId == THROWABLE || classId.asString() == "java/lang/Exception" || classId.asString() == "kotlin/Exception"

/** Which exceptions the user wants to hear about. */
internal class ExceptionFilter(private val unchecked: UncheckedMode, private val ignored: IgnoreList) {
    private val answers = HashMap<ExceptionType, Verdict>()

    private enum class Verdict { CHECKED, UNCHECKED, NEVER }

    context(_: KaSession)
    fun reports(exception: ExceptionType, declared: Boolean): Boolean =
        when (answers.getOrPut(exception) { judge(exception) }) {
            Verdict.CHECKED -> true
            Verdict.UNCHECKED -> unchecked == UncheckedMode.DECLARED_OR_THROWN || declared && unchecked == UncheckedMode.DECLARED
            Verdict.NEVER -> false
        }

    context(_: KaSession)
    private fun judge(exception: ExceptionType): Verdict = when {
        // Coroutines use it to stop. Catching it by accident breaks them.
        exception.isCancellation() -> Verdict.NEVER
        ignored.matches(exception.fqName) { exception.superNames() } -> Verdict.NEVER
        exception.isUnchecked() -> Verdict.UNCHECKED
        else -> Verdict.CHECKED
    }

    context(_: KaSession)
    private fun ExceptionType.superNames(): Sequence<String> =
        type.allSupertypes.mapNotNull { it.expandedSymbol?.classId?.asSingleFqName()?.asString() }
}
