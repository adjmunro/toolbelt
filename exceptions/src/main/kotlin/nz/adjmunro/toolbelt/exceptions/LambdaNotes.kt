package nz.adjmunro.toolbelt.exceptions

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import com.intellij.util.PathUtil

/** What the user can tell us about a function's lambda. The file names and format are Csense's. */
enum class LambdaNote(val fileName: String) {
    RUNS_IN_PLACE(".callthough.throws"),
    CATCHES_EVERYTHING(".ignore.throws"),
}

/** The lines of those files, `fully.qualified.function parameterName`, read from the project root. */
internal class LambdaNotes private constructor(private val entries: Map<LambdaNote, Set<String>>) {
    fun find(function: String, parameter: String): LambdaNote? {
        val line = "$function $parameter"
        return entries.entries.firstOrNull { line in it.value }?.key
    }

    companion object {
        fun of(project: Project): LambdaNotes = CachedValuesManager.getManager(project).getCachedValue(project) {
            CachedValueProvider.Result.create(
                LambdaNotes(LambdaNote.entries.associateWith { note -> file(project, note)?.let(::read).orEmpty() }),
                dependencies(project),
            )
        }

        /** What a cached answer that used the notes depends on. */
        fun dependencies(project: Project): List<Any> =
            LambdaNote.entries.mapNotNull { file(project, it) } + VirtualFileManager.VFS_STRUCTURE_MODIFICATIONS

        /** Call on the EDT, outside a write action. */
        fun add(project: Project, note: LambdaNote, function: String, parameter: String) {
            val root = project.guessProjectDir() ?: return
            WriteCommandAction.writeCommandAction(project).withName("Add to ${note.fileName}").run<java.io.IOException> {
                val file = root.findOrCreateChildData(this, note.fileName)
                val before = VfsUtil.loadText(file)
                val gap = if (before.isEmpty() || before.endsWith("\n")) "" else "\n"
                VfsUtil.saveText(file, "$before$gap$function $parameter\n")
            }
        }

        private fun file(project: Project, note: LambdaNote): VirtualFile? =
            project.guessProjectDir()?.findChild(note.fileName)?.takeIf { it.isValid && !it.isDirectory }

        private fun read(file: VirtualFile): Set<String> = VfsUtil.loadText(file).lineSequence()
            .map { it.trim().split(WHITESPACE).joinToString(" ") }
            .filter(String::isNotEmpty)
            .toSet()

        private val WHITESPACE = Regex("\\s+")
    }
}

/** Neither file is source code, so the platform doesn't refresh the editors when one changes. */
class LambdaNotesListener(private val project: Project) : BulkFileListener {
    override fun after(events: List<VFileEvent>) {
        if (events.any { event -> LambdaNote.entries.any { it.fileName == PathUtil.getFileName(event.path) } }) recheckOpenFiles(project)
    }
}
