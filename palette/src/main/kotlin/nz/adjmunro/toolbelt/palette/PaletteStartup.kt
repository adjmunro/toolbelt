package nz.adjmunro.toolbelt.palette

import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import com.intellij.openapi.wm.ToolWindowManager

/** Brings the palettes back with the project. Runs too when the plugin is loaded into a running IDE. */
internal class PaletteStartup : ProjectActivity {
    override suspend fun execute(project: Project) {
        // Runs once the IDE has its tool windows in place.
        ToolWindowManager.getInstance(project).invokeLater {
            if (!project.isDisposed) Palettes.getInstance(project).restore()
        }
    }
}
