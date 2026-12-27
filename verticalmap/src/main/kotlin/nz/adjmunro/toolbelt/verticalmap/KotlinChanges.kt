package nz.adjmunro.toolbelt.verticalmap

import com.intellij.openapi.Disposable
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.GeneratedSourcesFilter
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileContentChangeEvent
import com.intellij.openapi.vfs.newvfs.events.VFileDeleteEvent
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.openapi.vfs.newvfs.events.VFileMoveEvent
import com.intellij.openapi.vfs.newvfs.events.VFilePropertyChangeEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Counts the changes to the Kotlin files of the project, so that a map can say when it may be out of date. Made for the first map. */
@Service(Service.Level.PROJECT)
internal class KotlinChanges(private val project: Project) : Disposable {
    private val mutableCount = MutableStateFlow(0L)
    val count: StateFlow<Long> = mutableCount.asStateFlow()

    init {
        project.messageBus.connect(this).subscribe(VirtualFileManager.VFS_CHANGES, object : BulkFileListener {
            // Afterwards nobody knows whether they were in the project.
            override fun before(events: List<VFileEvent>) = count(events.filter { it is VFileDeleteEvent || it is VFileMoveEvent || it is VFilePropertyChangeEvent && it.isRename })

            // An edit counts when it is made, and not once more when it is saved.
            override fun after(events: List<VFileEvent>) = count(events.filterNot { it is VFileContentChangeEvent && it.isFromSave || it is VFileDeleteEvent || it is VFilePropertyChangeEvent && !it.isRename })
        })
        EditorFactory.getInstance().eventMulticaster.addDocumentListener(object : DocumentListener {
            override fun documentChanged(event: DocumentEvent) {
                if (VerticalMapFeature.isEnabled && FileDocumentManager.getInstance().getFile(event.document)?.let(::matters) == true) mutableCount.update { it + 1 }
            }
        }, this)
    }

    private fun count(events: List<VFileEvent>) {
        if (VerticalMapFeature.isEnabled && events.any { event -> event.file?.let(::matters) == true }) mutableCount.update { it + 1 }
    }

    /** Cheap, as it is asked about every file that changes, on the EDT. */
    private fun matters(file: VirtualFile): Boolean =
        (file.isDirectory || file.extension == "kt") && file.isValid && !project.isDisposed && ProjectFileIndex.getInstance(project).isInContent(file) &&
            // The search leaves out what is generated, and every build writes that.
            !GeneratedSourcesFilter.isGeneratedSourceByAnyFilter(file, project)

    override fun dispose() = Unit

    companion object {
        fun getInstance(project: Project): KotlinChanges = project.service()
    }
}
