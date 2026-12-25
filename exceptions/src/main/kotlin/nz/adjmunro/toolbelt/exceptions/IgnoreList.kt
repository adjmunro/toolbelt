package nz.adjmunro.toolbelt.exceptions

/**
 * The exceptions a project never wants to hear about, one pattern each:
 * - `a.b.C` is C and its subclasses
 * - `a.b.*` is one package
 * - `a.b.**` is a package and those below it
 */
class IgnoreList(patterns: Collection<String>) {
    private val classes = HashSet<String>()
    private val packages = HashSet<String>()
    private val packageTrees = HashSet<String>()

    init {
        for (pattern in patterns.map(String::trim)) when {
            pattern.isEmpty() -> {}
            pattern.endsWith(".**") -> packageTrees += pattern.removeSuffix(".**")
            pattern.endsWith(".*") -> packages += pattern.removeSuffix(".*")
            else -> classes += javaName(pattern)
        }
    }

    fun matches(fqName: String, superNames: () -> Sequence<String>): Boolean {
        val name = javaName(fqName)
        if (name in classes) return true
        val packageName = name.substringBeforeLast('.', "")
        if (packageName in packages) return true
        if (packageTrees.any { packageName == it || packageName.startsWith("$it.") }) return true
        // These two are everyone's ancestor, so matching subclasses would switch the inspection off.
        val inherited = classes - ROOTS
        return inherited.isNotEmpty() && superNames().any { javaName(it) in inherited }
    }

    private companion object {
        val ROOTS = setOf("java.lang.Exception", "java.lang.Throwable")

        /** Kotlin's own names for Java's exceptions, such as `kotlin.Exception`, are aliases. */
        fun javaName(name: String): String =
            if (name.startsWith("kotlin.") && name.count { it == '.' } == 1) "java.lang." + name.removePrefix("kotlin.") else name
    }
}
