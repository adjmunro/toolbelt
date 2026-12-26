package nz.adjmunro.toolbelt.catalogs

import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFile
import org.toml.lang.psi.TomlFile

/** Finds catalogue files. The only place that knows where they live and what they are called. */
internal object CatalogFiles {
    private const val FOLDER = "gradle"

    /** Gradle's own, for `gradle/libs.versions.toml`. */
    private const val DEFAULT_NAME = "libs"

    fun isCatalog(file: VirtualFile?): Boolean = file != null && file.name.endsWith(Catalog.FILE_SUFFIX)

    fun asCatalog(file: PsiFile?): TomlFile? = (file as? TomlFile)?.takeIf { it.name.endsWith(Catalog.FILE_SUFFIX) }

    /** What scripts call the catalogue. Before a sync, that can only be told from its file: `libs.versions.toml` is `libs`. */
    fun nameOf(file: PsiFile): String {
        val nameOfFile = file.originalFile.name.removeSuffix(Catalog.FILE_SUFFIX)
        val names = file.originalFile.virtualFile?.let { SyncedModel.namesOf(file.project, it) }.orEmpty()
        return if (nameOfFile in names) nameOfFile else names.firstOrNull() ?: nameOfFile
    }

    /** The settings script of the build a catalogue belongs to: the nearest one above it. */
    fun settingsScript(catalog: VirtualFile): VirtualFile? =
        generateSequence(catalog.parent) { it.parent }
            // In Gradle's own order of preference.
            .firstNotNullOfOrNull { folder -> listOf("settings.gradle", "settings.gradle.kts").firstNotNullOfOrNull { folder.findChild(it) } }

    /** The folder of the build a catalogue belongs to. */
    fun buildRoot(catalog: VirtualFile): VirtualFile? =
        settingsScript(catalog)?.parent ?: catalog.parent?.let { if (it.name == FOLDER) it.parent else it }

    /**
     * The catalogue a script means by [name]. The synced model knows of custom names and places. Before a
     * sync, look for the conventional file in the script's folder and those above it.
     */
    fun find(script: PsiFile, name: String): TomlFile? {
        val file = SyncedModel.catalogsFor(script)[name] ?: fromConvention(script, name) ?: return null
        return script.manager.findFile(file) as? TomlFile
    }

    /** The names of the catalogues that [script] can use. */
    fun namesFor(script: PsiFile): Set<String> = setOf(DEFAULT_NAME) + SyncedModel.catalogsFor(script).keys

    private fun fromConvention(script: PsiFile, name: String): VirtualFile? {
        if (!name.all { it.isLetterOrDigit() || it == '_' }) return null
        val folder = script.originalFile.virtualFile?.parent
        return generateSequence(folder) { it.parent }
            .firstNotNullOfOrNull { it.findFileByRelativePath("$FOLDER/$name${Catalog.FILE_SUFFIX}") }
    }

    fun isOpen(file: PsiFile): Boolean {
        val virtualFile = file.originalFile.virtualFile ?: return false
        return FileEditorManager.getInstance(file.project).isFileOpen(virtualFile)
    }
}
