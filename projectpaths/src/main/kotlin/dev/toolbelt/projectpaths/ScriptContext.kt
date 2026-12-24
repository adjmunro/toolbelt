package dev.toolbelt.projectpaths

import com.intellij.openapi.project.Project
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFile

/** `.kts` alone only counts inside build logic, so ordinary Kotlin scripts are left alone. */
internal fun isGradleScript(file: VirtualFile): Boolean {
    val name = file.name
    return name.endsWith(".gradle") || name.endsWith(".gradle.kts") ||
        name.endsWith(".kts") && file.path.contains("/build-logic/")
}

/** A settings script, or a precompiled settings plugin such as `x.settings.gradle.kts`. */
internal fun isSettingsScript(name: String): Boolean =
    name in SETTINGS_FILE_NAMES || name.endsWith(".settings.gradle.kts") || name.endsWith(".settings.gradle")

/** Where a script's project paths lead. */
internal class ScriptContext(
    /** The build its absolute paths refer to. */
    val view: BuildView,
    /** The build the file is part of. Differs from [view] for a precompiled script plugin. */
    private val ownView: BuildView,
    /** The project a relative path starts from, or null when it can't be told. */
    val currentProject: String?,
    val isSettings: Boolean,
    private val isPrecompiled: Boolean,
    private val isStray: Boolean,
) {
    /** Whether we know enough to call a path wrong. Never before a successful sync. */
    val canFlag: Boolean
        get() = !isStray && view.syncedMainRoot != null

    fun find(path: String): ProjectEntry? = view.projects[path] ?: ownView.projects[path]

    /** Whether a missing directory is worth mentioning for an `include` here. */
    val canCheckDirectories: Boolean
        get() = isSettings && !isPrecompiled && view.settings?.movesUnknownProjects != true
}

internal fun scriptContext(psiFile: PsiFile): ScriptContext? {
    if (!ProjectPathsFeature.isEnabled) return null
    val file = psiFile.originalFile.virtualFile ?: return null
    if (!isGradleScript(file)) return null
    val project = psiFile.project
    val synced = syncedBuilds(project)
    val root = buildRootOf(file, synced) ?: return null
    val ownView = buildView(project, root) ?: return null

    val relative = VfsUtilCore.getRelativePath(file, root) ?: return null
    val isBuildFile = file.name == "build.gradle" || file.name == "build.gradle.kts"
    val isOwnScript = isBuildFile || file.name in SETTINGS_FILE_NAMES
    // A convention plugin in build logic is applied elsewhere, so its paths are the main build's.
    // The project whose directory the script sits in.
    val currentProject = file.parent?.let(ownView::pathOf)
    // A convention plugin in build logic is applied elsewhere, so its paths are the main build's.
    val isPrecompiled = !isOwnScript && currentProject == null && "/src/main/" in "/$relative"
    val view = if (isPrecompiled) consumerView(project, ownView) else ownView

    // Outside a project directory, a build.gradle that no settings script includes, or a script under
    // src that isn't a plugin, is a sample or test data rather than part of this build.
    val isStray = !isPrecompiled && currentProject == null && (isBuildFile || "/src/" in "/$relative")
    return ScriptContext(
        view = view,
        ownView = ownView,
        currentProject = currentProject,
        isSettings = isSettingsScript(file.name),
        isPrecompiled = isPrecompiled,
        isStray = isStray,
    )
}

/** The nearest directory above [file] that starts a Gradle build. */
private fun buildRootOf(file: VirtualFile, synced: List<SyncedBuild>): VirtualFile? =
    generateSequence(file.parent) { it.parent }.firstOrNull { dir ->
        dir.name == "buildSrc" || settingsFileIn(dir) != null || synced.any { FileUtil.pathsEqual(it.root, dir.path) }
    }

/** The build that applies the plugins of [plugins]: the synced root, or else the outermost settings above it. */
private fun consumerView(project: Project, plugins: BuildView): BuildView {
    val root = plugins.syncedMainRoot?.let(plugins.root.fileSystem::findFileByPath)
        ?: generateSequence(plugins.root) { it.parent }.lastOrNull { settingsFileIn(it) != null }
    return root?.let { buildView(project, it) } ?: plugins
}
