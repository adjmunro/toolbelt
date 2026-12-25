package nz.adjmunro.toolbelt.catalogs

import com.intellij.codeInsight.daemon.GutterName
import com.intellij.codeInsight.daemon.LineMarkerInfo
import com.intellij.codeInsight.daemon.LineMarkerProviderDescriptor
import com.intellij.icons.AllIcons
import com.intellij.ide.DataManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.markup.GutterIconRenderer
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.SmartPsiElementPointer
import com.intellij.psi.createSmartPointer
import com.intellij.psi.impl.source.tree.LeafPsiElement
import com.intellij.ui.awt.RelativePoint
import org.toml.lang.psi.TomlFile
import org.toml.lang.psi.TomlKeySegment
import org.toml.lang.psi.TomlLiteral

/** A `[versions]` entry, or a library or plugin with its version inline, that could be newer. */
internal class Update(
    val declared: DeclaredVersion,
    /** Everything the version applies to. Never empty. */
    val users: List<Dependency>,
    val offer: Versions.Offer,
    private val published: Published,
) {
    val current: String get() = declared.exact!!

    /** Notes for [version], from the first user. Libraries that share a version share a project. */
    fun releaseNotes(version: String): ReleaseNotesTarget {
        val user = users.first()
        val repository = published.repository
        // A public site has no page for a private library, and shouldn't learn its name.
        val fallback = if (PublicRepositories.isPublic(repository)) WebPages.artefact(user)
        else MavenClient.getInstance().folderUrl(repository, user.coordinate)
        return ReleaseNotesTarget(user.coordinate, version, repository, fallback)
    }

    companion object {
        /** Null if there is nothing to offer, or if any user of the version isn't known yet. */
        fun find(file: TomlFile, entry: Entry): Update? {
            val catalog = Catalog.of(file)
            val (declared, users) = when (entry) {
                is VersionEntry -> entry.version to catalog.usersOf(entry)
                is Dependency -> (entry.version?.takeIf { entry.versionRef == null } ?: return null) to listOf(entry)
                is BundleEntry -> return null
            }
            val current = declared.exact?.takeIf { declared.canRaise } ?: return null
            if (users.isEmpty()) return null
            // A plugin made for this very version, such as KSP 2.1.0-1.0.28 for Kotlin 2.1.0, would be left behind.
            if (catalog.dependencies.any { user -> user.version?.exact?.let { Versions.isPinnedTo(it, current) } == true }) return null
            val lookup = VersionLookup.getInstance(file.project)
            val published = users.map { lookup.known(it) ?: return null }
            val offer = Versions.offer(current, published.map { it.versions }, CatalogsSettings.getInstance().state.preReleases)
            return offer?.let { Update(declared, users, it, published.first()) }
        }
    }
}

/**
 * Lint already underlines some outdated versions, mostly Google's, and can set the newest. This adds what it
 * doesn't do: every repository, the release notes, and versions shared by several libraries.
 */
internal class UpdateGutter : LineMarkerProviderDescriptor(), DumbAware {
    override fun getName(): @GutterName String = "Newer version in catalogue"
    override fun getIcon() = AllIcons.Ide.Notification.IdeUpdate

    override fun getLineMarkerInfo(element: PsiElement): LineMarkerInfo<*>? {
        if (element !is LeafPsiElement || !CatalogsSettings.isOn { it.updates }) return null
        val file = CatalogFiles.asCatalog(element.containingFile) ?: return null
        val entry = UpdateActions.entryOf(file, element) ?: return null
        val update = Update.find(file, entry) ?: return null

        val text = "Version ${update.offer.best} is available, ${update.current} is declared"
        return LineMarkerInfo(
            element, element.textRange, icon, { text },
            { event, clicked ->
                // The file may have changed since the icon was drawn, so look again.
                val now = UpdateActions.at(file, clicked) ?: return@LineMarkerInfo
                JBPopupFactory.getInstance().createActionGroupPopup(
                    null, now, DataManager.getInstance().getDataContext(event.component),
                    JBPopupFactory.ActionSelectionAid.SPEEDSEARCH, true,
                ).show(RelativePoint(event))
            },
            GutterIconRenderer.Alignment.LEFT, { text },
        )
    }

    /** Called with a whole batch of elements, so the place to start a lookup for the file. */
    override fun collectSlowLineMarkers(elements: List<PsiElement>, result: MutableCollection<in LineMarkerInfo<*>>) {
        if (!CatalogsSettings.isOn { it.updates }) return
        val file = CatalogFiles.asCatalog(elements.firstOrNull()?.containingFile) ?: return
        VersionLookup.getInstance(file.project).refresh(file)
        LocalArtifacts.getInstance().refresh(file.project)
    }
}

internal object UpdateActions {
    private const val MAX_COPY_ITEMS = 8

    /** The popup for the entry whose key is [element], or null if there is nothing to offer any more. */
    fun at(file: TomlFile, element: PsiElement): DefaultActionGroup? =
        entryOf(file, element)?.let { Update.find(file, it) }?.let { group(file, it) }

    fun entryOf(file: TomlFile, element: PsiElement): Entry? {
        val key = element.parent as? TomlKeySegment ?: return null
        return Catalog.of(file).entryOf(key)
    }

    fun group(file: TomlFile, update: Update): DefaultActionGroup {
        val group = DefaultActionGroup()
        val versions = listOfNotNull(update.offer.stable, update.offer.preRelease)
        val literal = update.declared.exactLiteral
        if (literal != null) versions.forEach { group.add(SetVersionAction(literal.createSmartPointer(), update.current, it)) }
        versions.forEach { group.add(ReleaseNotesAction(it, update.releaseNotes(it))) }
        if (CatalogsSettings.isOn { it.copyDeclaration }) {
            group.addSeparator()
            for (user in update.users.take(MAX_COPY_ITEMS)) group.add(CopyTextAction(Declarations.accessorForm(file, user)))
        }
        return group
    }
}

internal class SetVersionAction(
    private val literal: SmartPsiElementPointer<TomlLiteral>,
    private val current: String,
    private val version: String,
) : DumbAwareAction("Set to $version", null, AllIcons.Actions.Edit) {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun actionPerformed(e: AnActionEvent) {
        val project = literal.project
        val file = literal.containingFile ?: return
        WriteCommandAction.runWriteCommandAction(project, "Set Version to $version", null, {
            val element = literal.element ?: return@runWriteCommandAction
            // The string may hold more than the version: "group:name:1.0", or "1.0!!".
            val start = element.text.lastIndexOf(current)
            val document = PsiDocumentManager.getInstance(project).getDocument(file) ?: return@runWriteCommandAction
            if (start < 0) return@runWriteCommandAction
            val offset = element.textRange.startOffset + start
            document.replaceString(offset, offset + current.length, version)
        }, file)
    }
}

internal class ReleaseNotesAction(version: String, private val target: ReleaseNotesTarget) :
    DumbAwareAction("Release Notes for $version", null, AllIcons.General.Web) {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun actionPerformed(e: AnActionEvent) {
        ReleaseNotes.getInstance(e.project ?: return).open(target)
    }
}
