package nz.adjmunro.toolbelt.projectpaths

import com.intellij.openapi.project.Project
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFile
import nz.adjmunro.toolbelt.gradlemodel.BuildView
import nz.adjmunro.toolbelt.gradlemodel.ProjectEntry
import nz.adjmunro.toolbelt.gradlemodel.SETTINGS_FILE_NAMES
import nz.adjmunro.toolbelt.gradlemodel.SyncedBuild
import nz.adjmunro.toolbelt.gradlemodel.buildView
import nz.adjmunro.toolbelt.gradlemodel.settingsFileIn
import nz.adjmunro.toolbelt.gradlemodel.syncedBuilds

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
    /** Other builds a path may belong to. Only a precompiled script plugin has any. */
    private val otherViews: List<BuildView>,
    /** The project a relative path starts from, or null when it can't be told. */
    val currentProject: String?,
    val isSettings: Boolean,
    private val isPrecompiled: Boolean,
    private val isUnjudgeable: Boolean,
) {
    /** Whether we know enough to call a path wrong. Never before a successful sync. */
    val canFlag: Boolean
        get() = !isUnjudgeable && view.synced != null

    fun find(path: String): ProjectEntry? =
        view.projects[path] ?: otherViews.firstNotNullOfOrNull { it.projects[path] }

    fun mayHaveUnread(path: String): Boolean = view.mayHaveUnread(path) || otherViews.any { it.mayHaveUnread(path) }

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

    // Empty for a module kept outside its build's directory.
    val relative = VfsUtilCore.getRelativePath(file, root).orEmpty()
    val isBuildFile = file.name == "build.gradle" || file.name == "build.gradle.kts"
    val isOwnScript = isBuildFile || file.name in SETTINGS_FILE_NAMES
    // The project whose directory the script sits in.
    val currentProject = file.parent?.let(ownView::pathOf)
    // A convention plugin in build logic is applied elsewhere, so its paths are the main build's.
    val isPrecompiled = !isOwnScript && currentProject == null && "/src/main/" in "/$relative"
    val view = if (isPrecompiled) consumerView(project, ownView) else ownView
    // Any build might apply the plugin, so a path one of them has is not wrong.
    val otherViews = if (!isPrecompiled) {
        emptyList()
    } else {
        listOf(ownView) + synced.mapNotNull { build ->
            root.fileSystem.findFileByPath(build.root)?.let { buildView(project, it) }
        }
    }

    val isUnjudgeable = if (isPrecompiled) {
        // In a repository that only holds plugins, nobody knows what projects their users have.
        view.root == ownView.root
    } else {
        // Outside a project directory, a build.gradle that no settings script includes, or a script
        // under src that isn't a plugin, is a sample or test data rather than part of this build.
        currentProject == null && (isBuildFile || "/src/" in "/$relative")
    }
    return ScriptContext(
        view = view,
        otherViews = otherViews,
        currentProject = currentProject,
        isSettings = isSettingsScript(file.name),
        isPrecompiled = isPrecompiled,
        isUnjudgeable = isUnjudgeable,
    )
}

/** The directory of the build [file] belongs to. */
private fun buildRootOf(file: VirtualFile, synced: List<SyncedBuild>): VirtualFile? {
    // A settings script always starts a build of its own.
    if (file.name in SETTINGS_FILE_NAMES) return file.parent
    return generateSequence(file.parent) { it.parent }.firstNotNullOfOrNull { dir ->
        fun isHere(path: String) = FileUtil.pathsEqual(path, dir.path)
        when {
            synced.any { isHere(it.root) } -> dir
            // A module may have a settings script of its own, to be built alone as well.
            else -> synced.firstOrNull { build -> build.projects.values.any(::isHere) }
                ?.let { dir.fileSystem.findFileByPath(it.root) }
                ?: dir.takeIf { it.name == "buildSrc" || settingsFileIn(it) != null }
        }
    }
}

/** The build that applies the plugins of [plugins]: the synced root, or else the outermost settings above it. */
private fun consumerView(project: Project, plugins: BuildView): BuildView {
    val root = plugins.synced?.mainRoot?.let(plugins.root.fileSystem::findFileByPath)
        ?: generateSequence(plugins.root) { it.parent }.lastOrNull { settingsFileIn(it) != null }
    return root?.let { buildView(project, it) } ?: plugins
}
