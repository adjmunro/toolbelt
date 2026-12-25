package nz.adjmunro.toolbelt.catalogs

import com.intellij.codeInsight.completion.CompletionContributor
import com.intellij.codeInsight.completion.CompletionParameters
import com.intellij.codeInsight.completion.CompletionResultSet
import com.intellij.codeInsight.completion.CompletionSorter
import com.intellij.codeInsight.completion.CompletionUtilCore
import com.intellij.codeInsight.completion.InsertHandler
import com.intellij.codeInsight.completion.PrefixMatcher
import com.intellij.codeInsight.completion.PrioritizedLookupElement
import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.codeInsight.lookup.LookupElementWeigher
import com.intellij.openapi.project.DumbAware
import com.intellij.psi.util.parentOfType
import com.intellij.psi.util.parents
import org.toml.lang.psi.TomlArray
import org.toml.lang.psi.TomlFile
import org.toml.lang.psi.TomlHeaderOwner
import org.toml.lang.psi.TomlKeyValue
import org.toml.lang.psi.TomlKeyValueOwner
import org.toml.lang.psi.TomlLiteral

/**
 * Completes strings in a catalogue. The IDE does much of this already: tables, keys, bundle members, `version.ref`
 * and the libraries it finds in Gradle's cache. So this lets the IDE go first and then adds only what is missing,
 * which is mostly plugins, versions in `[versions]`, and versions from the metadata cache.
 */
internal class CatalogCompletion : CompletionContributor(), DumbAware {
    override fun fillCompletionVariants(parameters: CompletionParameters, result: CompletionResultSet) {
        if (!CatalogsSettings.isOn { it.completion }) return
        val original = CatalogFiles.asCatalog(parameters.originalFile) ?: return
        val literal = parameters.position.parent as? TomlLiteral ?: return
        val path = path(literal) ?: return
        LocalArtifacts.getInstance().refresh(original.project)

        val typed = parameters.position.text.substringBefore(CompletionUtilCore.DUMMY_IDENTIFIER_TRIMMED).trimStart('"', '\'')
        val ours = result.withPrefixMatcher(ContainsMatcher(typed))
        val suggestions = Suggestions(original, literal, parameters.offset).at(path)

        // For a name or a version the IDE offers those of everything Google has. Ours fit the rest of the entry, so
        // they go on top.
        val first = if (isVersion(path) || path.last() == "name") suggestions.toSet() else emptySet()
        // The usual sorter would lift the IDE's 4.0.0 to our 4.0.0-alpha1, as the shorter of the two.
        val ordered = ours.withRelevanceSorter(CompletionSorter.emptySorter().weigh(OrderWeigher(first.toList())))
        first.forEach { ordered.addElement(element(it, 0.0)) }
        val seen = first.toHashSet()
        result.runRemainingContributors(parameters) {
            val text = it.lookupElement.lookupString
            if (text !in first) {
                seen += text
                result.passResult(it)
            }
        }
        suggestions.filter { seen.add(it) }.forEachIndexed { index, text -> ours.addElement(element(text, -index.toDouble())) }
    }

    private fun isVersion(path: List<String>) =
        path.size == 2 && path[0] == "versions" || path.size > 2 && path.last() != "ref" && path[if (path[0] == "versions") 0 else 2].startsWith("version")

    private fun element(text: String, priority: Double): LookupElement =
        PrioritizedLookupElement.withPriority(LookupElementBuilder.create(text).withInsertHandler(REPLACE_REST), priority)

    /** Section, alias and keys leading to a value: `libraries, okhttp, version, ref`. */
    private fun path(literal: TomlLiteral): List<String>? {
        val names = ArrayDeque<String>()
        for (element in literal.parents(withSelf = false)) {
            val key = when (element) {
                is TomlKeyValue -> element.key
                is TomlHeaderOwner -> element.header.key ?: return null
                else -> continue
            }
            key.segments.asReversed().forEach { names.addFirst(it.name ?: return null) }
        }
        return names
    }

    private class Suggestions(file: TomlFile, private val literal: TomlLiteral, offset: Int) {
        private val catalog = Catalog.of(file)

        /** Half typed, so it's no source of suggestions. */
        private val current = catalog.entryAt(offset)
        private val libraries = catalog.libraries.filter { it !== current }
        private val plugins = catalog.plugins.filter { it !== current }
        private val local = LocalArtifacts.getInstance().versions
        private val lookup = VersionLookup.getInstance(file.project)

        fun at(path: List<String>): List<String> {
            val (section, alias) = path.takeIf { it.size >= 2 } ?: return emptyList()
            val key = path.drop(2).joinToString(".")
            return when (section) {
                "versions" -> if (key.isEmpty() || key in RICH) sharedVersions(alias) else emptyList()
                "bundles" -> bundleMembers()
                "libraries" -> when (key) {
                    "" -> coordinates().flatMap { c -> (listOfNotNull(newest(versions(c)))).map { "$c:$it" } }
                    "module" -> coordinates().map { it.toString() }
                    "group" -> coordinates().filter { c -> sibling("name").let { it.isEmpty() || it == c.name } }.map { it.group }.distinct()
                    "name" -> coordinates().filter { c -> sibling("group").let { it.isEmpty() || it == c.group } }.map { it.name }.distinct()
                    "version.ref" -> versionAliases()
                    else -> versionsAt(key) { catalog.libraries.firstOrNull { it.alias == alias }?.coordinate ?: libraryBeside() }
                }
                "plugins" -> when (key) {
                    "" -> pluginIds().flatMap { id -> listOfNotNull(newest(versions(marker(id)))).map { "$id:$it" } }
                    "id" -> pluginIds()
                    "version.ref" -> versionAliases()
                    else -> versionsAt(key) { sibling("id").ifEmpty { null }?.let(::marker) }
                }
                else -> emptyList()
            }
        }

        private fun versionsAt(key: String, coordinate: () -> Coordinate?): List<String> {
            if (key != "version" && key.removePrefix("version.") !in RICH) return emptyList()
            return newestFirst(versions(coordinate() ?: return emptyList()))
        }

        /** Versions that every user of a `[versions]` entry has. */
        private fun sharedVersions(alias: String): List<String> {
            val entry = catalog.versions.firstOrNull { it.alias == alias }
            // While the string is empty the entry isn't a version yet, but its users still name it.
            val name = Accessors.normalise(entry?.alias ?: alias)
            val users = catalog.dependencies.filter { it.versionRef != null && Accessors.normalise(it.versionRef) == name }
            val known = users.map { versions(it.coordinate) }.filter { it.isNotEmpty() }
            return newestFirst(if (known.isEmpty()) emptySet() else known.reduce { common, next -> common intersect next })
        }

        private fun versionAliases() = catalog.versions.map { it.alias }

        private fun bundleMembers(): List<String> {
            val present = literal.parentOfType<TomlArray>()?.elements?.mapNotNull { it.string() }.orEmpty().toSet()
            return catalog.libraries.map { it.alias }.filter { it !in present }
        }

        private fun coordinates(): List<Coordinate> =
            (libraries.map { it.coordinate } + local.keys.filter { !it.name.endsWith(MARKER_SUFFIX) }).distinct().sortedBy { it.toString() }

        private fun pluginIds(): List<String> =
            (plugins.map { it.id } + local.keys.filter { it.name.endsWith(MARKER_SUFFIX) }.map { it.group }).distinct().sorted()

        private fun marker(id: String) = Coordinate(id, id + MARKER_SUFFIX)

        private fun versions(coordinate: Coordinate): Set<String> =
            local[coordinate].orEmpty() + lookup.versions(coordinate) +
                (libraries + plugins).filter { it.coordinate == coordinate }.mapNotNull { it.version?.exact }

        private fun newestFirst(versions: Set<String>) = versions.sortedWith(Versions.ORDER.reversed())

        private fun newest(versions: Set<String>) =
            versions.filter(Versions::isStable).ifEmpty { versions }.maxWithOrNull(Versions.ORDER)

        private fun libraryBeside(): Coordinate? {
            sibling("module").split(":").takeIf { it.size == 2 }?.let { return Coordinate(it[0], it[1]) }
            return Coordinate(sibling("group").ifEmpty { return null }, sibling("name").ifEmpty { return null })
        }

        /** The string under [key] in the same entry, or an empty one. */
        private fun sibling(key: String): String {
            for (owner in literal.parents(withSelf = false)) {
                val entries = (owner as? TomlKeyValueOwner)?.entries ?: continue
                entries.firstOrNull { it.key.text == key }?.let { return it.value?.string().orEmpty() }
            }
            return ""
        }
    }

    /** `okhttp` should find `com.squareup.okhttp3:okhttp`. */
    private class ContainsMatcher(prefix: String) : PrefixMatcher(prefix) {
        override fun prefixMatches(name: String) = name.contains(prefix, ignoreCase = true)
        override fun cloneWithPrefix(prefix: String) = ContainsMatcher(prefix)
        override fun isStartMatch(name: String) = name.startsWith(prefix, ignoreCase = true)
    }

    private class OrderWeigher(private val order: List<String>) : LookupElementWeigher("toolbelt.catalogs.order") {
        override fun weigh(element: LookupElement): Int = order.indexOf(element.lookupString)
    }

    private companion object {
        const val MARKER_SUFFIX = ".gradle.plugin"
        val RICH = setOf("require", "strictly", "prefer")

        /** Replaces what was in the string after the caret. */
        val REPLACE_REST = InsertHandler<LookupElement> { context, _ ->
            val literal = context.file.findElementAt(context.tailOffset - 1)?.parent as? TomlLiteral ?: return@InsertHandler
            val text = literal.text
            val end = literal.textRange.endOffset - if (text.length > 1 && text.last() == text.first()) 1 else 0
            if (end > context.tailOffset) context.document.deleteString(context.tailOffset, end)
        }
    }
}
