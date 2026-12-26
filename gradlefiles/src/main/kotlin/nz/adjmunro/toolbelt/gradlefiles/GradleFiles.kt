package nz.adjmunro.toolbelt.gradlefiles

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ReadConstraint
import com.intellij.openapi.application.constrainedReadAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.externalSystem.ExternalSystemManager
import com.intellij.openapi.externalSystem.service.project.manage.ProjectDataImportListener
import com.intellij.openapi.externalSystem.settings.ExternalProjectSettings
import com.intellij.openapi.externalSystem.settings.ExternalSystemSettingsListenerEx
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileContentChangeEvent
import com.intellij.openapi.vfs.newvfs.events.VFileCreateEvent
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.openapi.vfs.newvfs.events.VFilePropertyChangeEvent
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import nz.adjmunro.toolbelt.core.FeatureToggleListener
import nz.adjmunro.toolbelt.gradlemodel.linkedGradleRoots
import org.jetbrains.plugins.gradle.settings.GradleSettings

/** Reads the Gradle files of a project, and says when they may have changed. */
@Service(Service.Level.PROJECT)
internal class GradleFiles(private val project: Project) : Disposable {
    // Holds one, however many files a branch switch changes.
    private val mutableChanges = MutableSharedFlow<Unit>(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST).apply { tryEmit(Unit) }
    val changes: SharedFlow<Unit> = mutableChanges.asSharedFlow()

    /** When the project may have come to use Gradle, or stopped. Someone listens to this all the time, so an edit doesn't count. */
    private val mutableLinks = MutableSharedFlow<Unit>(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST).apply { tryEmit(Unit) }
    val links: SharedFlow<Unit> = mutableLinks.asSharedFlow()

    init {
        project.messageBus.connect(this).subscribe(VirtualFileManager.VFS_CHANGES, object : BulkFileListener {
            override fun after(events: List<VFileEvent>) {
                if (!GradleFilesFeature.isEnabled) return
                if (events.any(::mayMatter)) mutableChanges.tryEmit(Unit)
                if (events.any { it !is VFileContentChangeEvent && mayMatter(it) }) mutableLinks.tryEmit(Unit)
            }
        })
        // An edit counts before it is saved.
        EditorFactory.getInstance().eventMulticaster.addDocumentListener(object : DocumentListener {
            override fun documentChanged(event: DocumentEvent) {
                if (!GradleFilesFeature.isEnabled) return
                if (FileDocumentManager.getInstance().getFile(event.document)?.let { isScript(it.name) } == true) mutableChanges.tryEmit(Unit)
            }
        }, this)
    }

    fun changed() {
        mutableChanges.tryEmit(Unit)
        mutableLinks.tryEmit(Unit)
    }

    suspend fun read(): List<BuildFiles> = constrainedReadAction(ReadConstraint.withDocumentsCommitted(project)) { readGradleFiles(project) }

    suspend fun isAvailable(): Boolean = GradleFilesFeature.isEnabled && readAction { linkedGradleRoots(project).isNotEmpty() }

    override fun dispose() = Unit

    /** Cheap, as it is asked about every file that changes, on the EDT. A yes too many only costs a read. */
    private fun mayMatter(event: VFileEvent): Boolean {
        if (isGenerated(event.path)) return false
        return when (event) {
            is VFileContentChangeEvent -> isScript(event.file.name)
            is VFileCreateEvent -> event.isDirectory || isListed(event.childName)
            is VFilePropertyChangeEvent ->
                event.isRename && (event.file.isDirectory || isListed(event.oldValue as String) || isListed(event.newValue as String))
            else -> event.file.let { it == null || it.isDirectory || isListed(it.name) }
        }
    }

    /** Whether [path] is in a folder that Gradle or Git writes to. The project itself may be under one that is called build. */
    private fun isGenerated(path: String): Boolean {
        if (GENERATED.none { it in path }) return false
        val roots = GradleSettings.getInstance(project).linkedProjectsSettings.mapNotNull { it.externalProjectPath } + listOfNotNull(project.basePath)
        val inProject = roots.filter { FileUtil.isAncestor(it, path, true) }.map { path.removePrefix(it) }.minByOrNull { it.length } ?: return false
        return GENERATED.any { it in inProject }
    }

    private fun isScript(name: String) = name.endsWith(".gradle") || name.endsWith(".kts")

    private fun isListed(name: String) = isScript(name) || name.endsWith(".toml") || name.endsWith(".properties")

    companion object {
        private val GENERATED = listOf("/build/", "/.gradle/", "/.git/")

        fun getInstance(project: Project): GradleFiles = project.service()

        /** Only if someone is listening. The IDE says a project is linked long before it has finished opening. */
        fun changed(project: Project) {
            if (!project.isDisposed) project.serviceIfCreated<GradleFiles>()?.changed()
        }
    }
}

internal class GradleFilesToggleListener : FeatureToggleListener {
    override fun featureToggled(featureId: String, enabled: Boolean) {
        if (featureId == GradleFilesFeature.id) ProjectManager.getInstance().openProjects.forEach(GradleFiles::changed)
    }
}

internal class GradleFilesSyncListener(private val project: Project) : ProjectDataImportListener {
    override fun onImportFinished(projectPath: String?) = GradleFiles.changed(project)

    override fun onImportFailed(projectPath: String?, t: Throwable) = GradleFiles.changed(project)
}

internal class GradleFilesLinkListener : ExternalSystemSettingsListenerEx {
    override fun onProjectsLoaded(project: Project, manager: ExternalSystemManager<*, *, *, *, *>, settings: Collection<ExternalProjectSettings>) =
        GradleFiles.changed(project)

    override fun onProjectsLinked(project: Project, manager: ExternalSystemManager<*, *, *, *, *>, settings: Collection<ExternalProjectSettings>) =
        GradleFiles.changed(project)

    override fun onProjectsUnlinked(project: Project, manager: ExternalSystemManager<*, *, *, *, *>, linkedProjectPaths: Set<String>) =
        GradleFiles.changed(project)
}
