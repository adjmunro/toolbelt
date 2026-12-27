package nz.adjmunro.toolbelt.catalogs

import com.intellij.psi.PsiElement
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import org.toml.lang.psi.TomlArray
import org.toml.lang.psi.TomlFile
import org.toml.lang.psi.TomlInlineTable
import org.toml.lang.psi.TomlKeySegment
import org.toml.lang.psi.TomlKeyValue
import org.toml.lang.psi.TomlLiteral
import org.toml.lang.psi.TomlTable
import org.toml.lang.psi.TomlValue
import org.toml.lang.psi.ext.TomlLiteralKind
import org.toml.lang.psi.ext.kind

data class Coordinate(val group: String, val name: String) {
    override fun toString() = "$group:$name"
}

/** A version as Gradle reads it: one string, or the parts of a rich version. */
internal class DeclaredVersion(
    val require: String? = null,
    val strictly: String? = null,
    val prefer: String? = null,
    val reject: List<String> = emptyList(),
    /** The literal behind each part. */
    private val literals: Map<String, TomlLiteral> = emptyMap(),
) {
    private val parts = listOfNotNull(
        require?.let { "require" to it }, strictly?.let { "strictly" to it }, prefer?.let { "prefer" to it },
    )

    /** The one version this asks for, or null for a range or a dynamic version. */
    val exact: String?
        get() = (prefer ?: require ?: strictly)?.takeIf { Versions.isExact(it) }

    /** The literal to rewrite. Null if it has escapes, because then the text isn't the version. */
    val exactLiteral: TomlLiteral?
        get() = parts.singleOrNull()?.let { literals[it.first] }?.takeIf { exact != null && '\\' !in it.text }

    /**
     * Whether another version can simply take the place of this one. With several parts set, changing one would
     * contradict the others.
     */
    val canRaise: Boolean
        get() = reject.isEmpty() && exactLiteral != null

    /** Snapshots live elsewhere, and "unspecified" is what people give to plugins of their own build. */
    val isWorthLookingUp: Boolean
        get() = toString().let { text -> text.any(Char::isDigit) && !text.contains("SNAPSHOT", ignoreCase = true) }

    /** Written the way Gradle's own reports write it. */
    override fun toString(): String {
        if (strictly == null && prefer == null && reject.isEmpty()) return require.orEmpty()
        return listOfNotNull(
            strictly?.let { "strictly $it" },
            require?.let { "require $it" },
            prefer?.let { "prefer $it" },
            reject.takeIf { it.isNotEmpty() }?.let { "reject ${it.joinToString(" & ")}" },
        ).joinToString("; ", "{", "}")
    }
}

internal sealed class Entry(val alias: String, val key: TomlKeySegment, val element: PsiElement) {
    /** Without the catalogue's name: `foo.bar`, `plugins.foo`. */
    abstract val accessor: String
}

internal class VersionEntry(alias: String, key: TomlKeySegment, element: PsiElement, val version: DeclaredVersion) :
    Entry(alias, key, element) {
    override val accessor get() = "versions." + Accessors.accessor(alias)
}

/** Something with a version: a library or a plugin. */
internal sealed class Dependency(
    alias: String,
    key: TomlKeySegment,
    element: PsiElement,
    /** Null when the entry has no version, or refers to one that doesn't exist. */
    val version: DeclaredVersion?,
    val versionRef: String?,
) : Entry(alias, key, element) {
    abstract val coordinate: Coordinate
    abstract val notation: String

    val brokenRef: Boolean get() = versionRef != null && version == null

    fun notationWithVersion(): String = if (version == null) notation else "$notation:$version"
}

internal class LibraryEntry(
    alias: String, key: TomlKeySegment, element: PsiElement, version: DeclaredVersion?, versionRef: String?,
    override val coordinate: Coordinate,
    /** The strings that name the library, for Cmd-click. */
    val nameLiterals: List<TomlLiteral>,
) : Dependency(alias, key, element, version, versionRef) {
    override val accessor get() = Accessors.accessor(alias)
    override val notation get() = coordinate.toString()
}

internal class PluginEntry(
    alias: String, key: TomlKeySegment, element: PsiElement, version: DeclaredVersion?, versionRef: String?,
    val id: String,
) : Dependency(alias, key, element, version, versionRef) {
    override val accessor get() = "plugins." + Accessors.accessor(alias)

    /** The marker artefact Gradle looks up for a plugin ID. */
    override val coordinate get() = Coordinate(id, "$id.gradle.plugin")
    override val notation get() = id
}

internal class BundleEntry(alias: String, key: TomlKeySegment, element: PsiElement, val members: List<String>) :
    Entry(alias, key, element) {
    override val accessor get() = "bundles." + Accessors.accessor(alias)
}

/** What a `*.versions.toml` file declares. Holds PSI, so use it within the read action that got it. */
internal class Catalog private constructor(file: TomlFile) {
    private val root = Node(null, null).apply { addFile(file) }

    val versions: List<VersionEntry> = section("versions") { alias, node ->
        node.version()?.let { VersionEntry(alias, node.key!!, node.element!!, it) }
    }
    private val versionsByAlias = versions.associateBy { Accessors.normalise(it.alias) }

    val libraries: List<LibraryEntry> = section("libraries") { alias, node -> library(alias, node) }
    val plugins: List<PluginEntry> = section("plugins") { alias, node -> plugin(alias, node) }
    val bundles: List<BundleEntry> = section("bundles") { alias, node ->
        (node.value as? TomlArray)?.let { array ->
            BundleEntry(alias, node.key!!, node.element!!, array.elements.mapNotNull { it.string() })
        }
    }

    val dependencies: List<Dependency> get() = libraries + plugins
    val entries: List<Entry> get() = versions + libraries + plugins + bundles

    private val byAccessor: Map<String, Entry> = entries.associateBy { it.accessor }
    private val byKey: Map<TomlKeySegment, Entry> = entries.associateBy { it.key }
    private val librariesByAlias = libraries.associateBy { Accessors.normalise(it.alias) }

    /** [accessor] is the part after the catalogue's name. */
    fun find(accessor: String): Entry? = byAccessor[Accessors.accessor(accessor)]

    /** The entry behind the [names] after the catalogue's own in a script. */
    fun find(names: List<String>): Entry? =
        find(names.joinToString("."))
            // libs.foo.orNull, where foo is the entry.
            ?: names.takeIf { it.size > 1 && it.last() in PROVIDER_PROPERTIES }?.let { find(it.dropLast(1).joinToString(".")) }

    /** The entry that this key names. */
    fun entryOf(key: TomlKeySegment): Entry? = byKey[key]

    fun library(alias: String): LibraryEntry? = librariesByAlias[Accessors.normalise(alias)]

    /** Everything whose version comes from this `[versions]` entry. */
    fun usersOf(version: VersionEntry): List<Dependency> {
        val alias = Accessors.normalise(version.alias)
        return dependencies.filter { it.versionRef != null && Accessors.normalise(it.versionRef) == alias }
    }

    /** The entry whose text covers [offset]. */
    fun entryAt(offset: Int): Entry? = entries.firstOrNull { it.element.textRange.containsOffset(offset) }

    private fun <T : Entry> section(name: String, read: (String, Node) -> T?): List<T> =
        root.children[name]?.children.orEmpty().mapNotNull { (alias, node) ->
            if (node.key == null || node.element == null) null else read(alias, node)
        }

    private fun library(alias: String, node: Node): LibraryEntry? {
        node.value?.string()?.let { text ->
            val parts = text.split(":")
            if (parts.size < 2 || parts[0].isBlank() || parts[1].isBlank()) return null
            val literal = node.value as TomlLiteral
            val version = parts.getOrNull(2)?.let { shorthand(it, literal) }
            return LibraryEntry(alias, node.key!!, node.element!!, version, null, Coordinate(parts[0], parts[1]), listOf(literal))
        }
        val module = node.children["module"]
        val group = node.children["group"]
        val name = node.children["name"]
        val coordinate = module?.value?.string()?.split(":")?.takeIf { it.size == 2 }?.let { Coordinate(it[0], it[1]) }
            ?: Coordinate(group?.value?.string() ?: return null, name?.value?.string() ?: return null)
        val (version, ref) = versionOf(node)
        val literals = listOfNotNull(module, group, name).mapNotNull { it.value as? TomlLiteral }
        return LibraryEntry(alias, node.key!!, node.element!!, version, ref, coordinate, literals)
    }

    private fun plugin(alias: String, node: Node): PluginEntry? {
        node.value?.string()?.let { text ->
            val id = text.substringBefore(":").ifBlank { return null }
            val version = text.substringAfter(":", "").ifEmpty { null }?.let { shorthand(it, node.value as TomlLiteral) }
            return PluginEntry(alias, node.key!!, node.element!!, version, null, id)
        }
        val id = node.children["id"]?.value?.string() ?: return null
        val (version, ref) = versionOf(node)
        return PluginEntry(alias, node.key!!, node.element!!, version, ref, id)
    }

    private fun versionOf(node: Node): Pair<DeclaredVersion?, String?> {
        val version = node.children["version"] ?: return null to null
        val ref = version.children["ref"]?.value?.string() ?: return version.version() to null
        return versionsByAlias[Accessors.normalise(ref)]?.version to ref
    }

    companion object {
        const val FILE_SUFFIX = ".versions.toml"
        private val PROVIDER_PROPERTIES = setOf("orNull", "isPresent", "present")

        fun of(file: TomlFile): Catalog = CachedValuesManager.getCachedValue(file) {
            CachedValueProvider.Result.create(Catalog(file), file)
        }

        /** `1.7!!` means strictly 1.7, and `[1.7, 1.8[!!1.7.25` strictly the range but preferably 1.7.25. */
        private fun shorthand(text: String, literal: TomlLiteral): DeclaredVersion {
            if ("!!" !in text) return DeclaredVersion(require = text, literals = mapOf("require" to literal))
            val prefer = text.substringAfter("!!").ifEmpty { null }
            return DeclaredVersion(
                strictly = text.substringBefore("!!"),
                prefer = prefer,
                literals = mapOf("strictly" to literal, "prefer" to literal),
            )
        }
    }

    /**
     * TOML lets the same table be written inline, with dotted keys or as `[libraries.foo]`. This folds the
     * three into one tree.
     */
    private class Node(val key: TomlKeySegment?, val element: PsiElement?) {
        val children = LinkedHashMap<String, Node>()
        var value: TomlValue? = null

        fun addFile(file: TomlFile) {
            for (child in file.children) when (child) {
                is TomlTable -> descend(child.header.key?.segments ?: continue, child)?.addAll(child.entries)
                is TomlKeyValue -> addAll(listOf(child))
            }
        }

        private fun addAll(entries: List<TomlKeyValue>) {
            for (entry in entries) {
                val node = descend(entry.key.segments, entry) ?: continue
                when (val value = entry.value) {
                    is TomlInlineTable -> node.addAll(value.entries)
                    else -> node.value = value
                }
            }
        }

        private fun descend(segments: List<TomlKeySegment>, element: PsiElement): Node? {
            var node = this
            for (segment in segments) {
                val name = segment.name ?: return null
                node = node.children.getOrPut(name) { Node(segment, element) }
            }
            return node
        }

        fun version(): DeclaredVersion? {
            value?.string()?.let { return shorthand(it, value as TomlLiteral) }
            if (children.isEmpty()) return null
            val literals = children.mapNotNull { (name, node) -> (node.value as? TomlLiteral)?.let { name to it } }.toMap()
            fun text(name: String) = literals[name]?.string()
            val reject = (children["reject"]?.value as? TomlArray)?.elements?.mapNotNull { it.string() }.orEmpty()
            val rejectAll = literals["rejectAll"]?.text == "true"
            val version = DeclaredVersion(
                text("require"), text("strictly"), text("prefer"), if (rejectAll) listOf("all versions") else reject, literals,
            )
            return version.takeIf { it.toString().isNotEmpty() }
        }
    }
}

internal fun TomlValue.string(): String? = ((this as? TomlLiteral)?.kind as? TomlLiteralKind.String)?.value
