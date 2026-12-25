package nz.adjmunro.toolbelt.projectpaths

import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.openapi.project.ProjectManager
import nz.adjmunro.toolbelt.core.FeatureToggleListener

/** Redraws warnings and gutter icons when the feature is switched on or off. */
class ProjectPathsToggle : FeatureToggleListener {
    override fun featureToggled(featureId: String, enabled: Boolean) {
        if (featureId != ProjectPathsFeature.id) return
        for (project in ProjectManager.getInstance().openProjects) {
            DaemonCodeAnalyzer.getInstance(project).restart("Toolbelt project paths toggled")
        }
    }
}
