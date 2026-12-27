package nz.adjmunro.toolbelt.verticalmap.library

import nz.adjmunro.toolbelt.verticalmap.LibraryCall
import nz.adjmunro.toolbelt.verticalmap.Reach
import nz.adjmunro.toolbelt.verticalmap.hasAnnotation
import nz.adjmunro.toolbelt.verticalmap.original
import nz.adjmunro.toolbelt.verticalmap.sourceClass
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.scopes.memberScope
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolOrigin
import org.jetbrains.kotlin.analysis.api.symbols.classSymbol
import org.jetbrains.kotlin.analysis.api.symbols.symbol
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.fullyExpandedType
import org.jetbrains.kotlin.analysis.api.types.lowerBoundIfFlexible
import org.jetbrains.kotlin.analysis.api.types.type
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import org.jetbrains.kotlin.psi.psiUtil.plainContent

/**
 * A DAO, and nothing else. A repository that wraps two calls in `withTransaction` still leads to its DAOs, and the class of
 * the database only hands them out.
 */
internal object Room : LibraryRule {
    override fun reach(declaration: KtClassOrObject): Reach? = Reach.STORAGE.takeIf { declaration.hasAnnotation("Dao") }

    context(_: KaSession)
    override fun fillers(read: KtNamedFunction, store: KtClassOrObject): List<KtNamedFunction> {
        val tables = read.tables()
        val returned = read.symbol.returnType.classes().flatMapTo(HashSet()) { it.withEmbedded() }
        // As the class has them, because the entity can be a type argument that it gives to a shared interface.
        val functions = store.classSymbol?.memberScope?.callables.orEmpty().filterIsInstance<KaNamedFunctionSymbol>()
        return functions.mapNotNull { function ->
            val declaration = function.original.takeIf { it.origin == KaSymbolOrigin.SOURCE }?.psi as? KtNamedFunction ?: return@mapNotNull null
            if (declaration == read || declaration.hasAnnotation("Delete", "Query", "RawQuery")) return@mapNotNull null
            val taken = function.valueParameters.flatMap { it.returnType.classes() }.filter { it.hasAnnotation("Entity") }
            declaration.takeIf { taken.any { it in returned || it.tableName() in tables } }
        }.toList()
    }

    /** The tables that the query names. A function that only returns part of a row has no other link to them. */
    private fun KtNamedFunction.tables(): Set<String> {
        val query = annotationEntries.firstOrNull { it.shortName?.asString() == "Query" }?.stringArgument() ?: return emptySet()
        return TABLE.findAll(query).mapTo(HashSet()) { it.groupValues[1].lowercase() }
    }

    private fun KtClassOrObject.tableName(): String {
        val entity = annotationEntries.first { it.shortName?.asString() == "Entity" }
        return (entity.stringArgument("tableName") ?: name.orEmpty()).lowercase()
    }

    private fun KtAnnotationEntry.stringArgument(name: String? = null): String? {
        val argument = valueArguments.firstOrNull { it.getArgumentName()?.asName?.asString() == name } ?: valueArguments.firstOrNull().takeIf { name == null }
        return (argument?.getArgumentExpression() as? KtStringTemplateExpression)?.plainContent
    }

    /** The row of an entity can be a property of what the query returns. */
    context(_: KaSession)
    private fun KtClassOrObject.withEmbedded(): List<KtClassOrObject> {
        val embedded = primaryConstructorParameters.filter { it.hasAnnotation("Embedded") }.map(KtParameter::getTypeReference) +
            declarations.filter { it is KtProperty && it.hasAnnotation("Embedded") }.map { (it as KtProperty).typeReference }
        return listOf(this) + embedded.mapNotNull { it?.type?.sourceClass() }
    }

    private val TABLE = Regex("""\b(?:from|join)\s+[`"]?(\w+)""", RegexOption.IGNORE_CASE)
}

/** The classes of the project in it, such as `Topic` in `Flow<List<Topic>>`. */
context(_: KaSession)
internal fun KaType.classes(): List<KtClassOrObject> {
    val arguments = (lowerBoundIfFlexible().fullyExpandedType as? KaClassType)?.typeArguments.orEmpty()
    return listOfNotNull(sourceClass()) + arguments.flatMap { it.type?.classes().orEmpty() }
}

/** Whoever reads or writes a DataStore, but not whoever only names a key. */
internal object DataStore : LibraryRule {
    override val packages = listOf("androidx.datastore")

    override fun reach(call: LibraryCall): Reach? =
        Reach.SETTINGS.takeIf { call.owner == STORE || call.receiver == STORE || call.name in DELEGATES }

    private const val STORE = "androidx.datastore.core.DataStore"
    private val DELEGATES = setOf("androidx.datastore.preferences.preferencesDataStore", "androidx.datastore.dataStore")
}

internal object SharedPreferences : LibraryRule {
    // PreferenceManager has moved between packages, and Context has a function for it that needs no import.
    override val packages = listOf("android.content", "android.preference", "androidx.preference", "androidx.core.content")

    override fun reach(call: LibraryCall): Reach? = Reach.SETTINGS.takeIf {
        call.owner in PREFERENCES || call.receiver in PREFERENCES || call.name.endsWith(".getSharedPreferences") || call.name.endsWith(".getDefaultSharedPreferences")
    }

    private val PREFERENCES = setOf("android.content.SharedPreferences", "android.content.SharedPreferences.Editor")
}
