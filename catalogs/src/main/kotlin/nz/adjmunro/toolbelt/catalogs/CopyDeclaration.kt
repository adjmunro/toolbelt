package nz.adjmunro.toolbelt.catalogs

import com.intellij.icons.AllIcons
import com.intellij.modcommand.ActionContext
import com.intellij.modcommand.ModCommand
import com.intellij.modcommand.ModCommandAction
import com.intellij.modcommand.Presentation
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.psi.PsiFile
import java.awt.datatransfer.StringSelection

/** The lines a build script needs to use a catalogue entry. */
internal object Declarations {
    /** `implementation(libs.foo)`, or `alias(libs.plugins.foo)`. */
    fun accessorForm(file: PsiFile, entry: Entry): String {
        val accessor = "${CatalogFiles.nameOf(file)}.${entry.accessor}"
        return when (entry) {
            is PluginEntry -> "alias($accessor)"
            is LibraryEntry -> if (isBom(entry)) "implementation(platform($accessor))" else "implementation($accessor)"
            is BundleEntry -> "implementation($accessor)"
            is VersionEntry -> accessor
        }
    }

    /** The same without the catalogue: `group:name:version`, or `id("foo") version "1.0"`. */
    fun rawForm(catalog: Catalog, entry: Entry): String = when (entry) {
        is PluginEntry -> """id("${entry.id}")""" + plainVersion(entry)?.let { """ version "$it"""" }.orEmpty()
        is LibraryEntry -> entry.coordinate.toString() + plainVersion(entry)?.let { ":$it" }.orEmpty()
        is BundleEntry -> entry.members.mapNotNull(catalog::library).joinToString("\n") { rawForm(catalog, it) }
        is VersionEntry -> entry.version.exact.orEmpty()
    }

    private fun plainVersion(entry: Dependency) = entry.version?.let { it.exact ?: it.require ?: it.strictly }

    private fun isBom(entry: LibraryEntry) = entry.coordinate.name == "bom" || entry.coordinate.name.endsWith("-bom")

    /** The library, plugin or bundle at [offset], if copying is on. */
    fun entryAt(file: PsiFile?, offset: Int): Pair<Catalog, Entry>? {
        if (!CatalogsSettings.isOn { it.copyDeclaration }) return null
        val catalog = Catalog.of(CatalogFiles.asCatalog(file) ?: return null)
        val entry = catalog.entryAt(offset)?.takeIf { it !is VersionEntry } ?: return null
        return catalog to entry
    }
}

internal class CopyTextAction(private val text: String) : DumbAwareAction("Copy $text", null, AllIcons.Actions.Copy) {
    init {
        // Underscores in an accessor are not mnemonics.
        templatePresentation.setText("Copy $text", false)
    }

    override fun getActionUpdateThread() = ActionUpdateThread.BGT
    override fun actionPerformed(e: AnActionEvent) = CopyPasteManager.getInstance().setContents(StringSelection(text))
}

internal abstract class CopyEntryAction : DumbAwareAction() {
    protected abstract fun text(file: PsiFile, catalog: Catalog, entry: Entry): String

    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val text = textAt(e)
        e.presentation.isEnabledAndVisible = text != null
        e.presentation.description = text
    }

    override fun actionPerformed(e: AnActionEvent) {
        CopyPasteManager.getInstance().setContents(StringSelection(textAt(e) ?: return))
    }

    private fun textAt(e: AnActionEvent): String? {
        val file = e.getData(CommonDataKeys.PSI_FILE) ?: return null
        val caret = e.getData(CommonDataKeys.CARET) ?: return null
        val (catalog, entry) = Declarations.entryAt(file, caret.offset) ?: return null
        return text(file, catalog, entry)
    }
}

internal class CopyDeclarationAction : CopyEntryAction() {
    override fun text(file: PsiFile, catalog: Catalog, entry: Entry) = Declarations.accessorForm(file, entry)
}

internal class CopyCoordinatesAction : CopyEntryAction() {
    override fun text(file: PsiFile, catalog: Catalog, entry: Entry) = Declarations.rawForm(catalog, entry)
}

internal abstract class CopyEntryIntention(private val family: String) : ModCommandAction, DumbAware {
    protected abstract fun text(file: PsiFile, catalog: Catalog, entry: Entry): String

    override fun getFamilyName() = family

    override fun getPresentation(context: ActionContext): Presentation? =
        textAt(context)?.let { Presentation.of("Copy ${it.lineSequence().first()}" + if ('\n' in it) " and the rest of the bundle" else "") }

    override fun perform(context: ActionContext): ModCommand =
        textAt(context)?.let { ModCommand.copyToClipboard(it) } ?: ModCommand.nop()

    private fun textAt(context: ActionContext): String? {
        val (catalog, entry) = Declarations.entryAt(context.file, context.offset) ?: return null
        return text(context.file, catalog, entry)
    }
}

internal class CopyDeclarationIntention : CopyEntryIntention("Copy dependency declaration") {
    override fun text(file: PsiFile, catalog: Catalog, entry: Entry) = Declarations.accessorForm(file, entry)
}

internal class CopyCoordinatesIntention : CopyEntryIntention("Copy dependency coordinates") {
    override fun text(file: PsiFile, catalog: Catalog, entry: Entry) = Declarations.rawForm(catalog, entry)
}
