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

/** Reads the Gradle files of a project, and says when they may have changed. */
@Service(Service.Level.PROJECT)
internal class GradleFiles(private val project: Project) : Disposable {
    private val reader = GradleFilesReader(project)

    // Holds one, however many files a branch switch changes.
    private val mutableChanges = MutableSharedFlow<Unit>(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST).apply { tryEmit(Unit) }
    val changes: SharedFlow<Unit> = mutableChanges.asSharedFlow()

    init {
        project.messageBus.connect(this).subscribe(VirtualFileManager.VFS_CHANGES, object : BulkFileListener {
            override fun after(events: List<VFileEvent>) {
                if (GradleFilesFeature.isEnabled && events.any(::mayMatter)) changed()
            }
        })
        // An edit counts before it is saved.
        EditorFactory.getInstance().eventMulticaster.addDocumentListener(object : DocumentListener {
            override fun documentChanged(event: DocumentEvent) {
                if (!GradleFilesFeature.isEnabled) return
                if (FileDocumentManager.getInstance().getFile(event.document)?.let { isScript(it.name) } == true) changed()
            }
        }, this)
    }

    fun changed() {
        mutableChanges.tryEmit(Unit)
    }

    suspend fun read(): List<GradleBuild> = constrainedReadAction(ReadConstraint.withDocumentsCommitted(project)) { reader.read() }

    suspend fun isAvailable(): Boolean = GradleFilesFeature.isEnabled && readAction { reader.linkedRoots().isNotEmpty() }

    override fun dispose() = Unit

    /** Cheap, as it is asked about every file that changes, on the EDT. A yes too many only costs a read. */
    private fun mayMatter(event: VFileEvent): Boolean {
        val path = event.path
        if ("/build/" in path || "/.gradle/" in path || "/.git/" in path) return false
        return when (event) {
            is VFileContentChangeEvent -> isScript(event.file.name)
            is VFileCreateEvent -> event.isDirectory || isListed(event.childName)
            is VFilePropertyChangeEvent ->
                event.isRename && (event.file.isDirectory || isListed(event.oldValue as String) || isListed(event.newValue as String))
            else -> event.file.let { it == null || it.isDirectory || isListed(it.name) }
        }
    }

    private fun isScript(name: String) = name.endsWith(".gradle") || name.endsWith(".kts")

    private fun isListed(name: String) = isScript(name) || name.endsWith(".toml") || name.endsWith(".properties")

    companion object {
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
