package nz.adjmunro.toolbelt.catalogs

import com.intellij.codeInsight.hint.HintManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.externalSystem.model.execution.ExternalSystemTaskExecutionSettings
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskId
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskNotificationListener
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskType
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nz.adjmunro.toolbelt.gradlemodel.gradleBuilds
import org.jetbrains.plugins.gradle.util.GradleConstants

/** Has the Dependency Analysis plugin look at a module again. Only ever starts from a click. */
@Service(Service.Level.PROJECT)
internal class DependencyCheck(private val project: Project, private val scope: CoroutineScope) {
    private class Check(val buildPath: String, val task: String, val name: String, val folders: List<VirtualFile>)

    fun run(script: VirtualFile, editor: Editor?) {
        scope.launch {
            val check = readAction { checkFor(script) }
            withContext(Dispatchers.EDT) {
                if (check != null) run(check)
                else if (editor != null) HintManager.getInstance().showErrorHint(editor, "No Gradle module has this script. Sync the project and try again.")
            }
        }
    }

    private fun checkFor(script: VirtualFile): Check? {
        for (build in gradleBuilds(project)) {
            val module = build.modules.firstOrNull { it.script == script } ?: continue
            val prefix = module.identityPath.trimEnd(':')
            // The script at the top is about all of them.
            return if (module.path == ":" && build.modules.size > 1) {
                Check(build.main.path, "$prefix:buildHealth", "Check dependencies of ${build.name}", build.modules.map { it.directory })
            } else {
                Check(build.main.path, "$prefix:projectHealth", "Check dependencies of ${module.identityPath}", listOf(module.directory))
            }
        }
        return null
    }

    private fun run(check: Check) {
        val settings = ExternalSystemTaskExecutionSettings().apply {
            externalSystemIdString = GradleConstants.SYSTEM_ID.id
            externalProjectPath = check.buildPath
            executionName = check.name
            taskNames = listOf(check.task)
        }
        // Gradle reads the files, not the editors.
        FileDocumentManager.getInstance().saveAllDocuments()
        val startedAt = System.currentTimeMillis()
        val reports = DependencyReports.getInstance(project)
        project.service<GradleTaskRunner>().run(settings) { isSuccess ->
            if (isSuccess) reports.checked(check.folders, startedAt)
            reports.refresh()
        }
    }

    companion object {
        fun getInstance(project: Project): DependencyCheck = project.service()
    }
}

internal class CheckDependenciesAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val project = e.project
        val script = e.getData(CommonDataKeys.VIRTUAL_FILE)
        e.presentation.isEnabledAndVisible = project != null && script != null && CatalogsSettings.isOn { it.dependencyFindings } &&
            DependencyReports.getInstance(project).hasPlugin(script)
    }

    override fun actionPerformed(e: AnActionEvent) {
        DependencyCheck.getInstance(e.project ?: return).run(e.getData(CommonDataKeys.VIRTUAL_FILE) ?: return, e.getData(CommonDataKeys.EDITOR))
    }
}

/** A run that someone starts another way, from the Gradle tool window for example, can write reports too. */
@JvmDefaultWithoutCompatibility
internal class DependencyReportListener : ExternalSystemTaskNotificationListener {
    override fun onEnd(projectPath: String, id: ExternalSystemTaskId) {
        if (id.type != ExternalSystemTaskType.EXECUTE_TASK || id.projectSystemId != GradleConstants.SYSTEM_ID) return
        if (!CatalogsSettings.isOn { it.dependencyFindings }) return
        id.findProject()?.let { DependencyReports.getInstance(it).refresh() }
    }
}
