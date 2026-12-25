package nz.adjmunro.toolbelt.gradlefiles

import com.intellij.openapi.vfs.VirtualFile

/** One row of the list. */
internal data class GradleFile(
    val file: VirtualFile,
    /** What tells it from the others: a module's path, a project's name, a plugin's ID, or the file's own name. */
    val label: String,
    /** Shown in grey after the label. */
    val detail: String?,
    val kind: Kind,
    /** What Gradle calls the module whose build script this is. */
    val modulePath: String? = null,
    /** Git may replace a file with a new one in the same place. Then this is what finds the row again. */
    val path: String = file.path,
) {
    enum class Kind {
        BUILD,
        MODULE,
        PLUGIN,
        APPLIED,
    }

    /** What you can type to jump to it. */
    val searchText: String get() = if (modulePath == ":") "$label root" else label

    /** Modules and plugins often share how they begin, so the end is what to keep when there is no room. */
    val differsAtEnd: Boolean get() = kind == Kind.MODULE || kind == Kind.PLUGIN
}

/** A Gradle build with its files, in the order they are shown. */
internal data class GradleBuild(
    val root: VirtualFile,
    val name: String,
    /** Where it is, if the name doesn't say. */
    val place: String?,
    val files: List<GradleFile>,
)
