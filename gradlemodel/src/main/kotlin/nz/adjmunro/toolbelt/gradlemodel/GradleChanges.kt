package nz.adjmunro.toolbelt.gradlemodel

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.externalSystem.ExternalSystemManager
import com.intellij.openapi.externalSystem.service.project.manage.ExternalProjectsManager
import com.intellij.openapi.externalSystem.service.project.manage.ProjectDataImportListener
import com.intellij.openapi.externalSystem.settings.ExternalProjectSettings
import com.intellij.openapi.externalSystem.settings.ExternalSystemSettingsListenerEx
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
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
import org.jetbrains.plugins.gradle.settings.GradleSettings

/**
 * Says when what this module knows about the project may have changed. Whoever listens hears it once at the start, and
 * has to read again to find out whether anything really did.
 */
@Service(Service.Level.PROJECT)
class GradleChanges(private val project: Project) : Disposable {
    // Holds one, however many files a branch switch changes.
    private val mutableChanges = MutableSharedFlow<Unit>(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST).apply { tryEmit(Unit) }

    /** After a sync, an edit to a script, saved or not, and when files come or go. */
    val changes: SharedFlow<Unit> = mutableChanges.asSharedFlow()

    private val mutableLinks = MutableSharedFlow<Unit>(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST).apply { tryEmit(Unit) }

    /** When the project may have come to use Gradle, or stopped. Someone listens to this all the time, so an edit doesn't count. */
    val links: SharedFlow<Unit> = mutableLinks.asSharedFlow()

    init {
        project.messageBus.connect(this).subscribe(VirtualFileManager.VFS_CHANGES, object : BulkFileListener {
            override fun after(events: List<VFileEvent>) {
                if (events.any(::mayMatter)) mutableChanges.tryEmit(Unit)
                if (events.any { it !is VFileContentChangeEvent && mayMatter(it) }) mutableLinks.tryEmit(Unit)
            }
        })
        // An edit counts before it is saved.
        EditorFactory.getInstance().eventMulticaster.addDocumentListener(object : DocumentListener {
            override fun beforeDocumentChange(event: DocumentEvent) {
                val file = FileDocumentManager.getInstance().getFile(event.document) ?: return
                if (isScript(file.name)) ModuleDependencies.getInstance(project).aboutToEdit(file, event.document)
            }

            override fun documentChanged(event: DocumentEvent) {
                if (FileDocumentManager.getInstance().getFile(event.document)?.let { isScript(it.name) } == true) mutableChanges.tryEmit(Unit)
            }
        }, this)
        // What the IDE kept of the last sync is only read once the project is open, and no one says so.
        ExternalProjectsManager.getInstance(project).runWhenInitialized(::changed)
    }

    /** For a change that only the caller knows about, such as a feature that has been switched on. */
    fun changed() {
        mutableChanges.tryEmit(Unit)
        mutableLinks.tryEmit(Unit)
    }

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

        fun getInstance(project: Project): GradleChanges = project.service()

        /** Only if someone is listening. The IDE says a project is linked long before it has finished opening. */
        fun changed(project: Project) {
            if (!project.isDisposed) project.serviceIfCreated<GradleChanges>()?.changed()
        }
    }
}

internal class GradleModelSyncListener(private val project: Project) : ProjectDataImportListener {
    override fun onImportFinished(projectPath: String?) {
        // First, so that whoever reads the scripts again finds what they said at the sync.
        runReadActionBlocking { GradleModel.getInstance(project).synced() }
        ModuleDependencies.getInstance(project).synced()
        GradleChanges.changed(project)
    }

    override fun onImportFailed(projectPath: String?, t: Throwable) = GradleChanges.changed(project)
}

internal class GradleChangesLinkListener : ExternalSystemSettingsListenerEx {
    override fun onProjectsLoaded(project: Project, manager: ExternalSystemManager<*, *, *, *, *>, settings: Collection<ExternalProjectSettings>) =
        GradleChanges.changed(project)

    override fun onProjectsLinked(project: Project, manager: ExternalSystemManager<*, *, *, *, *>, settings: Collection<ExternalProjectSettings>) =
        GradleChanges.changed(project)

    override fun onProjectsUnlinked(project: Project, manager: ExternalSystemManager<*, *, *, *, *>, linkedProjectPaths: Set<String>) =
        GradleChanges.changed(project)
}
