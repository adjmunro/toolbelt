package nz.adjmunro.toolbelt.catalogs

import com.intellij.codeInsight.hint.HintManager
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.externalSystem.model.execution.ExternalSystemTaskExecutionSettings
import com.intellij.openapi.externalSystem.service.execution.ProgressExecutionMode
import com.intellij.openapi.externalSystem.task.TaskCallback
import com.intellij.openapi.externalSystem.util.ExternalSystemUtil
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.ui.dsl.listCellRenderer.textListCellRenderer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nz.adjmunro.toolbelt.catalogs.SyncedModel.of
import org.jetbrains.plugins.gradle.settings.GradleExtensionsSettings
import org.jetbrains.plugins.gradle.util.GradleConstants

/**
 * Answers "why this version?" by running Gradle's `dependencyInsight`. The synced model lists the versions but
 * not the reasons, so there is no way to answer without Gradle. Only ever starts from a click.
 */
@Service(Service.Level.PROJECT)
internal class WhyThisVersion(private val project: Project, private val scope: CoroutineScope) {
    private class Question(val coordinate: Coordinate, val modules: List<GradleModule>)

    fun ask(editor: Editor, alias: String) {
        scope.launch {
            val question = readAction { question(editor, alias) } ?: return@launch
            withContext(Dispatchers.EDT) {
                when (question.modules.size) {
                    0 -> HintManager.getInstance().showErrorHint(
                        editor, "No module has ${question.coordinate} on its class path. Sync the project and try again.",
                    )
                    1 -> chooseConfiguration(editor, question.coordinate, question.modules.single())
                    else -> choose(editor, "Explain the Version in Which Module?", question.modules, { it.path }) {
                        chooseConfiguration(editor, question.coordinate, it)
                    }
                }
            }
        }
    }

    private fun question(editor: Editor, alias: String): Question? {
        val file = CatalogFiles.asCatalog(PsiDocumentManager.getInstance(project).getPsiFile(editor.document)) ?: return null
        val library = Catalog.of(file).library(alias) ?: return null
        val resolutions = SyncedModel.resolutions(project, file.virtualFile ?: return null).of(library.coordinate)
        // The modules worth asking about are the ones that got another version.
        val interesting = ResolvedHints.differing(library, resolutions).ifEmpty { resolutions }
        return Question(library.coordinate, interesting.map { it.module }.distinct().sortedBy { it.path })
    }

    private fun chooseConfiguration(editor: Editor, coordinate: Coordinate, module: GradleModule) {
        val names = GradleExtensionsSettings.getInstance(project).getExtensionsFor(module.buildPath, module.path)
            ?.configurations?.keys.orEmpty()
        val best = Configurations.best(names)
        when {
            best.size == 1 -> run(coordinate, module, best.single())
            best.isNotEmpty() -> choose(editor, "Explain the Version in Which Configuration?", best, { it }) { run(coordinate, module, it) }
            else -> Messages.showInputDialog(
                project, "Configuration of ${module.path} to look in:", "Why This Version?", null, "runtimeClasspath", null,
            )?.trim()?.ifEmpty { null }?.let { run(coordinate, module, it) }
        }
    }

    private fun run(coordinate: Coordinate, module: GradleModule, configuration: String) {
        val settings = ExternalSystemTaskExecutionSettings().apply {
            externalSystemIdString = GradleConstants.SYSTEM_ID.id
            externalProjectPath = module.buildPath
            executionName = "Why $coordinate in ${module.path}"
            taskNames = listOf(
                "${module.path.trimEnd(':')}:dependencyInsight", "--dependency", coordinate.toString(), "--configuration", configuration,
            )
        }
        project.service<GradleTaskRunner>().run(settings) {}
    }

    private fun <T> choose(editor: Editor, title: String, items: List<T>, name: (T) -> String, chosen: (T) -> Unit) {
        JBPopupFactory.getInstance().createPopupChooserBuilder(items)
            .setTitle(title)
            .setRenderer(textListCellRenderer { it?.let(name).orEmpty() })
            .setNamerForFiltering(name)
            .setItemChosenCallback(chosen)
            .createPopup()
            .showInBestPositionFor(editor)
    }

    companion object {
        fun getInstance(project: Project): WhyThisVersion = project.service()
    }
}

/** Hands a task to Gradle. An interface, so that a test can stand in for it. */
internal interface GradleTaskRunner {
    /** Calls [ended] on any thread, with whether it succeeded. */
    fun run(settings: ExternalSystemTaskExecutionSettings, ended: (Boolean) -> Unit)
}

/** The IDE's own Gradle runner, which shows its output in the Run tool window. */
internal class IdeGradleTaskRunner(private val project: Project) : GradleTaskRunner {
    override fun run(settings: ExternalSystemTaskExecutionSettings, ended: (Boolean) -> Unit) {
        val callback = object : TaskCallback {
            override fun onSuccess() = ended(true)
            override fun onFailure() = ended(false)
        }
        ExternalSystemUtil.runTask(
            settings, DefaultRunExecutor.EXECUTOR_ID, project, GradleConstants.SYSTEM_ID, callback, ProgressExecutionMode.IN_BACKGROUND_ASYNC,
        )
    }
}

internal object Configurations {
    private val NOISE = Regex("test|lint|metadata|benchmark", RegexOption.IGNORE_CASE)

    /** The run-time class paths a person is most likely to mean. More than one if there is no telling them apart. */
    fun best(names: Collection<String>): List<String> {
        val usable = names.filter { it.endsWith("untimeClasspath") && !NOISE.containsMatchIn(it) }.sorted()
        return usable.filter { it == "runtimeClasspath" }
            .ifEmpty { usable.filter { it.contains("debug", ignoreCase = true) } }
            .ifEmpty { usable }
    }
}

internal class WhyThisVersionAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible =
            e.project != null && libraryAt(e.getData(CommonDataKeys.PSI_FILE), e.getData(CommonDataKeys.CARET)?.offset) != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        val editor = e.getData(CommonDataKeys.EDITOR) ?: return
        val library = libraryAt(e.getData(CommonDataKeys.PSI_FILE), e.getData(CommonDataKeys.CARET)?.offset) ?: return
        WhyThisVersion.getInstance(e.project ?: return).ask(editor, library.alias)
    }

    private fun libraryAt(file: PsiFile?, offset: Int?): LibraryEntry? {
        if (offset == null || !CatalogsSettings.isOn { it.resolvedVersions }) return null
        return Catalog.of(CatalogFiles.asCatalog(file) ?: return null).entryAt(offset) as? LibraryEntry
    }
}
