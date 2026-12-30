package nz.adjmunro.toolbelt.projectpaths

import com.intellij.codeInsight.daemon.ProblemHighlightFilter
import com.intellij.codeInsight.lookup.Lookup
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.externalSystem.model.DataNode
import com.intellij.openapi.externalSystem.model.ProjectKeys
import com.intellij.openapi.externalSystem.model.internal.InternalExternalProjectInfo
import com.intellij.openapi.externalSystem.model.project.ModuleData
import com.intellij.openapi.externalSystem.model.project.ProjectData
import com.intellij.openapi.externalSystem.service.project.manage.ProjectDataImportListener
import com.intellij.openapi.externalSystem.service.project.manage.ProjectDataManagerImpl
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.UsefulTestCase
import com.intellij.testFramework.builders.EmptyModuleFixtureBuilder
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.testFramework.fixtures.IdeaTestFixtureFactory
import com.intellij.testFramework.fixtures.impl.TempDirTestFixtureImpl
import nz.adjmunro.toolbelt.core.ToolbeltSettings
import nz.adjmunro.toolbelt.core.testing.settleProjectSystem
import org.jetbrains.plugins.gradle.util.GradleConstants
import org.jetbrains.plugins.gradle.util.gradleIdentityPath
import org.jetbrains.plugins.gradle.util.gradlePath

/**
 * A multi-project build with build logic in an included build, on a real disk, because synced Gradle
 * data names directories by path. Nothing is synced until [sync] is called.
 */
abstract class GradleProjectTestCase : UsefulTestCase() {
    protected lateinit var fixture: CodeInsightTestFixture
    protected val project: Project get() = fixture.project
    protected val rootPath: String get() = fixture.tempDirPath
    private var syncStamp = 0L

    override fun setUp() {
        super.setUp()
        val factory = IdeaTestFixtureFactory.getFixtureFactory()
        val builder = factory.createFixtureBuilder(javaClass.simpleName)
        fixture = factory.createCodeInsightFixture(builder.fixture, TempDirTestFixtureImpl())
        builder.addModule(EmptyModuleFixtureBuilder::class.java).addContentRoot(fixture.tempDirPath)
        fixture.setUp()
        settleProjectSystem(project)
        highlightScriptsWithoutGradle()
        fixture.enableInspections(UnknownProjectPathInspection::class.java)

        write(
            "settings.gradle.kts",
            """
            pluginManagement { includeBuild("build-logic") }
            include(":app", ":core", ":feature:login")
            """,
        )
        write("build.gradle.kts")
        write("app/build.gradle.kts")
        write("core/build.gradle")
        write("feature/login/build.gradle.kts")
        write("build-logic/settings.gradle.kts", "include(\":convention\")\n")
        write("build-logic/convention/build.gradle.kts")
    }

    /**
     * In the IDE a `.gradle.kts` is highlighted once a Gradle sync has given it a script configuration.
     * A test has no Gradle, so drop the filter that waits for one.
     */
    private fun highlightScriptsWithoutGradle() {
        val filters = ExtensionPointName<ProblemHighlightFilter>("com.intellij.problemHighlightFilter")
        ExtensionTestUtil.maskExtensions(
            filters,
            filters.extensionList.filterNot { it.javaClass.simpleName == "ScriptProblemHighlightFilter" },
            testRootDisposable,
        )
    }

    override fun tearDown() {
        try {
            ToolbeltSettings.getInstance().loadState(ToolbeltSettings.Data())
            fixture.tearDown()
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    protected fun write(path: String, text: String = "") {
        fixture.addFileToProject(path, text.trimIndent())
    }

    /** Opens [path] with the given text. `<caret>` marks the caret. */
    protected fun open(path: String, text: String) {
        val existing = fixture.tempDirFixture.getFile(path)
        val file = existing ?: fixture.addFileToProject(path, "").virtualFile
        // An unsaved edit, such as an applied fix, would otherwise win over the new text.
        FileDocumentManager.getInstance().saveAllDocuments()
        runWriteAction { VfsUtil.saveText(file, text.trimIndent()) }
        PsiDocumentManager.getInstance(project).commitAllDocuments()
        fixture.configureFromExistingVirtualFile(file)
        val document = fixture.editor.document
        val caret = document.text.indexOf("<caret>")
        if (caret >= 0) {
            WriteCommandAction.runWriteCommandAction(project) {
                document.deleteString(caret, caret + "<caret>".length)
                PsiDocumentManager.getInstance(project).commitDocument(document)
            }
            fixture.editor.caretModel.moveToOffset(caret)
        }
    }

    /** What the lookup offers, or the one path completion inserted by itself. */
    protected fun complete(): List<String> {
        fixture.completeBasic()
        return fixture.lookupElementStrings.orEmpty()
    }

    protected fun choose(item: String) {
        val lookup = fixture.completeBasic()
        fixture.lookup.currentItem = lookup.single { it.lookupString == item }
        fixture.finishLookup(Lookup.NORMAL_SELECT_CHAR)
    }

    protected val text: String get() = fixture.editor.document.text

    /** Puts a synced model in place, as a successful Gradle sync would. */
    protected fun sync(vararg modules: SyncedModule = DEFAULT_MODULES, succeeded: Boolean = true) {
        val data = ProjectData(GradleConstants.SYSTEM_ID, "root", rootPath, rootPath)
        val structure = DataNode(ProjectKeys.PROJECT, data, null)
        for (module in modules) {
            val dir = if (module.dir.isEmpty()) rootPath else "$rootPath/${module.dir}"
            val moduleData = ModuleData(module.identity, GradleConstants.SYSTEM_ID, "", module.identity, dir, dir)
            moduleData.gradlePath = module.path
            moduleData.gradleIdentityPath = module.identity
            structure.createChild(ProjectKeys.MODULE, moduleData)
        }
        val info = InternalExternalProjectInfo(GradleConstants.SYSTEM_ID, rootPath, structure)
        // Never the same twice, as two syncs never are.
        syncStamp = maxOf(syncStamp + 1, System.currentTimeMillis())
        info.lastImportTimestamp = syncStamp
        info.lastSuccessfulImportTimestamp = if (succeeded) syncStamp else -1
        ProjectDataManagerImpl.getInstance().updateExternalProjectData(project, info)
        project.messageBus.syncPublisher(ProjectDataImportListener.TOPIC).onImportFinished(rootPath)
        // So that whatever a test writes next is plainly newer than the sync.
        Thread.sleep(20)
    }
}

class SyncedModule(val path: String, val dir: String, val identity: String = path)

val DEFAULT_MODULES = arrayOf(
    SyncedModule(":", ""),
    SyncedModule(":app", "app"),
    SyncedModule(":core", "core"),
    SyncedModule(":feature", "feature"),
    SyncedModule(":feature:login", "feature/login"),
    SyncedModule(":", "build-logic", identity = ":build-logic"),
    SyncedModule(":convention", "build-logic/convention", identity = ":build-logic:convention"),
)
