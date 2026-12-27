package nz.adjmunro.toolbelt.catalogs

import com.intellij.build.events.FinishEvent
import com.intellij.build.events.SuccessResult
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
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskNotificationEvent
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskNotificationListener
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskType
import com.intellij.openapi.externalSystem.model.task.event.ExternalSystemBuildEvent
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
    private class Check(val buildPath: String, val task: String, val name: String)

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
                Check(build.main.path, "$prefix:buildHealth", "Check dependencies of ${build.name}")
            } else {
                Check(build.main.path, "$prefix:projectHealth", "Check dependencies of ${module.identityPath}")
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
        project.service<GradleTaskRunner>().run(settings)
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

/**
 * Follows every run of Gradle, as a click in the Gradle tool window can write reports too. A run can fail and still have
 * written them, because a project can ask for a failure if there are findings.
 */
@JvmDefaultWithoutCompatibility
internal class DependencyReportListener : ExternalSystemTaskNotificationListener {
    override fun onStart(projectPath: String, id: ExternalSystemTaskId) {
        if (CatalogsSettings.isOn { it.dependencyFindings }) reportsOf(id)?.runStarted(id)
    }

    override fun onStatusChange(event: ExternalSystemTaskNotificationEvent) {
        val finished = (event as? ExternalSystemBuildEvent)?.buildEvent as? FinishEvent ?: return
        if (finished.message.endsWith(WRITES_REPORT) && finished.result is SuccessResult) {
            reportsOf(event.id)?.reportReady(event.id, finished.message.removeSuffix(WRITES_REPORT).ifEmpty { ":" })
        }
    }

    override fun onEnd(projectPath: String, id: ExternalSystemTaskId) {
        reportsOf(id)?.runEnded(id, projectPath)
    }

    private fun reportsOf(id: ExternalSystemTaskId): DependencyReports? =
        if (id.type == ExternalSystemTaskType.EXECUTE_TASK && id.projectSystemId == GradleConstants.SYSTEM_ID) {
            id.findProject()?.let(DependencyReports::getInstance)
        } else null

    private companion object {
        const val WRITES_REPORT = ":filterAdvice"
    }
}
