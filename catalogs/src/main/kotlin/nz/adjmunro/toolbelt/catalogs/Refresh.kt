package nz.adjmunro.toolbelt.catalogs

import com.intellij.codeInsight.hints.declarative.impl.DeclarativeInlayHintsPassFactory
import com.intellij.ide.trustedProjects.TrustedProjectsListener
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.components.service
import com.intellij.openapi.externalSystem.service.project.manage.ProjectDataImportListener
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import nz.adjmunro.toolbelt.core.FeatureToggleListener

/** After a change of settings: what may be asked and shown is different now. */
internal fun settingsChanged() {
    service<IdeHint>().update()
    for (project in ProjectManager.getInstance().openProjects) {
        VersionLookup.getInstance(project).reset()
        refreshOpenEditors(project)
    }
}

/** Redraws hints and gutter icons in every open catalogue and build script. */
internal fun refreshOpenEditors(project: Project) {
    ApplicationManager.getApplication().invokeLater({
        val editors = FileEditorManager.getInstance(project).allEditors.filterIsInstance<TextEditor>().filter { editor ->
            val name = editor.file?.name.orEmpty()
            CatalogFiles.isCatalog(editor.file) || name.endsWith(".gradle") || name.endsWith(".gradle.kts")
        }
        if (editors.isEmpty()) return@invokeLater
        // Gutter icons may be on their way right now, from what was known before. The IDE takes them for up to date once they
        // are there, even after a restart, and wouldn't look again until the next edit. A write action waits for them first.
        runWriteAction {
            // A plain daemon restart skips the hints as long as no file has changed.
            for (editor in editors) DeclarativeInlayHintsPassFactory.scheduleRecompute(editor.editor, project)
        }
    }, project.disposed)
}

internal class CatalogsToggleListener : FeatureToggleListener {
    override fun featureToggled(featureId: String, enabled: Boolean) {
        if (featureId == CatalogsFeature.id) settingsChanged()
    }
}

/** A sync changes the resolved versions and possibly the repositories. */
internal class CatalogsSyncListener(private val project: Project) : ProjectDataImportListener {
    override fun onImportFinished(projectPath: String?) {
        VersionLookup.getInstance(project).reset()
        refreshOpenEditors(project)
    }
}

/** Trust is what the first lookup in a project was waiting for. */
@JvmDefaultWithoutCompatibility
internal class CatalogsTrustListener : TrustedProjectsListener {
    override fun onProjectTrusted(project: Project) {
        VersionLookup.getInstance(project).reset()
        refreshOpenEditors(project)
    }
}
