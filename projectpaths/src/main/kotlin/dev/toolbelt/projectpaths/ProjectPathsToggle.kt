package dev.toolbelt.projectpaths

import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.openapi.project.ProjectManager
import dev.toolbelt.core.FeatureToggleListener

/** Redraws warnings and gutter icons when the feature is switched on or off. */
class ProjectPathsToggle : FeatureToggleListener {
    override fun featureToggled(featureId: String, enabled: Boolean) {
        if (featureId != ProjectPathsFeature.id) return
        for (project in ProjectManager.getInstance().openProjects) {
            DaemonCodeAnalyzer.getInstance(project).restart("Toolbelt project paths toggled")
        }
    }
}
