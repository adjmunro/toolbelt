package nz.adjmunro.toolbelt.expectactual

import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.externalSystem.service.project.manage.ProjectDataImportListener
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.roots.ModuleRootEvent
import com.intellij.openapi.roots.ModuleRootListener
import com.intellij.ide.util.PropertiesComponent
import nz.adjmunro.toolbelt.core.FeatureToggleListener
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Decides whether a project gets the tool window. A project that was multiplatform keeps it while its
 * modules are gone before the first sync, so the window can say so.
 */
@Service(Service.Level.PROJECT)
internal class ExpectActualAvailability(private val project: Project) {
    private val mutableChanges = MutableSharedFlow<Unit>(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST).apply { tryEmit(Unit) }
    val changes: SharedFlow<Unit> = mutableChanges.asSharedFlow()

    @Volatile
    private var imported = false

    fun recheck(imported: Boolean = false) {
        if (imported) this.imported = true
        mutableChanges.tryEmit(Unit)
    }

    suspend fun isAvailable(): Boolean {
        if (!ExpectActualFeature.isEnabled) return false
        val remembered = PropertiesComponent.getInstance(project)
        val multiplatform = readAction { !SourceSetGraph.get(project).isEmpty }
        // Only a finished sync proves that the project is not multiplatform any more.
        if (multiplatform || imported) remembered.setValue(WAS_MULTIPLATFORM, multiplatform)
        return multiplatform || remembered.getBoolean(WAS_MULTIPLATFORM)
    }

    companion object {
        const val WAS_MULTIPLATFORM = "nz.adjmunro.toolbelt.expectactual.multiplatform"
        fun getInstance(project: Project): ExpectActualAvailability = project.service()
    }
}

internal object ExpectActualRefresh {
    /** After a settings change: gutter icons, inspection and tool window in every open project. */
    fun everywhere() {
        for (project in ProjectManager.getInstance().openProjects) {
            if (project.isDisposed) continue
            ExpectActualAvailability.getInstance(project).recheck()
            ExpectActualToolWindow.panel(project)?.model?.refresh()
            DaemonCodeAnalyzer.getInstance(project).restart("Toolbelt expect and actual settings changed")
        }
    }
}

internal class ExpectActualToggleListener : FeatureToggleListener {
    override fun featureToggled(featureId: String, enabled: Boolean) {
        if (featureId == ExpectActualFeature.id) ExpectActualRefresh.everywhere()
    }
}

internal class ExpectActualRootsListener(private val project: Project) : ModuleRootListener {
    override fun rootsChanged(event: ModuleRootEvent) = ExpectActualAvailability.getInstance(project).recheck()
}

internal class ExpectActualSyncListener(private val project: Project) : ProjectDataImportListener {
    override fun onImportFinished(projectPath: String?) = ExpectActualAvailability.getInstance(project).recheck(imported = true)
}
