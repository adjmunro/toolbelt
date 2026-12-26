package nz.adjmunro.toolbelt.gradlemodel.testing

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.externalSystem.model.DataNode
import com.intellij.openapi.externalSystem.model.ProjectKeys
import com.intellij.openapi.externalSystem.model.internal.InternalExternalProjectInfo
import com.intellij.openapi.externalSystem.model.project.ContentRootData
import com.intellij.openapi.externalSystem.model.project.ExternalSystemSourceType
import com.intellij.openapi.externalSystem.model.project.ModuleData
import com.intellij.openapi.externalSystem.model.project.ModuleDependencyData
import com.intellij.openapi.externalSystem.model.project.ProjectData
import com.intellij.openapi.externalSystem.service.project.manage.ProjectDataImportListener
import com.intellij.openapi.externalSystem.service.project.manage.ProjectDataManagerImpl
import com.intellij.openapi.progress.runBlockingMaybeCancellable
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.DependencyScope
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.UsefulTestCase
import com.intellij.testFramework.builders.EmptyModuleFixtureBuilder
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.testFramework.fixtures.IdeaTestFixtureFactory
import com.intellij.testFramework.fixtures.impl.TempDirTestFixtureImpl
import org.jetbrains.plugins.gradle.model.data.GradleSourceSetData
import org.jetbrains.plugins.gradle.settings.GradleProjectSettings
import org.jetbrains.plugins.gradle.settings.GradleSettings
import org.jetbrains.plugins.gradle.util.GradleConstants
import org.jetbrains.plugins.gradle.util.gradleIdentityPath
import org.jetbrains.plugins.gradle.util.gradlePath
import java.nio.file.Files
import java.nio.file.Path

/** An empty folder, linked as a Gradle project, on a real disk as the synced model names folders by path. */
abstract class LinkedGradleTestCase : UsefulTestCase() {
    protected lateinit var fixture: CodeInsightTestFixture
    protected val project: Project get() = fixture.project
    /** One level down, so that a test can put a module next to it. */
    protected val rootPath: String get() = "${fixture.tempDirPath}/sandbox"
    private var syncStamp = 0L

    override fun setUp() {
        super.setUp()
        val factory = IdeaTestFixtureFactory.getFixtureFactory()
        val builder = factory.createFixtureBuilder(javaClass.simpleName)
        fixture = factory.createCodeInsightFixture(builder.fixture, TempDirTestFixtureImpl())
        builder.addModule(EmptyModuleFixtureBuilder::class.java).addContentRoot(fixture.tempDirPath)
        fixture.setUp()
        fixture.tempDirFixture.findOrCreateDir("sandbox")
        link(rootPath)
    }

    override fun tearDown() {
        try {
            link()
            fixture.tearDown()
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    protected fun link(vararg paths: String) {
        GradleSettings.getInstance(project).linkedProjectsSettings = paths.map { path ->
            GradleProjectSettings().also { it.externalProjectPath = path }
        }
    }

    protected fun write(path: String, text: String = "") {
        fixture.addFileToProject("sandbox/$path", text.trimIndent())
    }

    protected fun file(path: String): VirtualFile =
        LocalFileSystem.getInstance().refreshAndFindFileByPath("$rootPath/$path") ?: error("No $path")

    /** Changes a file and saves it, so that it is newer than any sync. */
    protected fun save(path: String, text: String) {
        val file = file(path)
        runWriteAction { VfsUtil.saveText(file, text.trimIndent()) }
        PsiDocumentManager.getInstance(project).commitAllDocuments()
    }

    protected fun delete(path: String) = runWriteAction { file(path).delete(this) }

    /**
     * Puts a synced model in place, as a successful Gradle sync would. [linked] is the folder the user opened, if that is a
     * symlink to [root]. If it isn't [isNew], it is one that the IDE has kept since it was last open.
     */
    protected fun sync(vararg modules: SyncedModule, root: String = rootPath, linked: String = root, isNew: Boolean = true) {
        val structure = DataNode(ProjectKeys.PROJECT, ProjectData(GradleConstants.SYSTEM_ID, "root", linked, linked), null)
        val sourceSets = HashMap<String, DataNode<GradleSourceSetData>>()
        val nodes = HashMap<String, DataNode<ModuleData>>()
        for (module in modules) {
            val dir = if (module.dir.isEmpty()) root else "$root/${module.dir}"
            val data = ModuleData(module.identity, GradleConstants.SYSTEM_ID, "", module.name, dir, dir)
            data.gradlePath = module.path
            data.gradleIdentityPath = module.identity
            val node = structure.createChild(ProjectKeys.MODULE, data)
            nodes[module.identity] = node
            for ((name, _, _, isTestSuite) in module.sourceSets) {
                val sourceSet = GradleSourceSetData("${module.identity}:$name", "${module.name.trim(':')}:$name", name, dir, dir)
                sourceSets[sourceSet.id] = node.createChild(GradleSourceSetData.KEY, sourceSet).apply {
                    val type = if (isTestSuite) ExternalSystemSourceType.TEST else ExternalSystemSourceType.SOURCE
                    createChild(ProjectKeys.CONTENT_ROOT, ContentRootData(GradleConstants.SYSTEM_ID, "$dir/src/$name").apply { storePath(type, "$dir/src/$name/kotlin") })
                }
            }
        }
        fun depend(from: DataNode<out ModuleData>, to: DataNode<out ModuleData>, scope: DependencyScope) =
            from.createChild(ProjectKeys.MODULE_DEPENDENCY, ModuleDependencyData(from.data, to.data).also { it.scope = scope })
        for (module in modules) {
            for ((id, scope) in module.dependsOn) depend(nodes.getValue(module.identity), nodes.getValue(id), scope)
            for ((name, compile, runtime) in module.sourceSets) {
                val from = sourceSets.getValue("${module.identity}:$name")
                for (id in compile) depend(from, sourceSets.getValue(id), DependencyScope.COMPILE)
                // The real model has every source set depend on itself.
                for (id in runtime + from.data.id) depend(from, sourceSets.getValue(id), DependencyScope.RUNTIME)
            }
        }
        val info = InternalExternalProjectInfo(GradleConstants.SYSTEM_ID, linked, structure)
        // Never the same twice, as two syncs never are.
        syncStamp = maxOf(syncStamp + 1, System.currentTimeMillis())
        info.lastImportTimestamp = syncStamp
        info.lastSuccessfulImportTimestamp = syncStamp
        ProjectDataManagerImpl.getInstance().updateExternalProjectData(project, info)
        if (isNew) project.messageBus.syncPublisher(ProjectDataImportListener.TOPIC).onImportFinished(linked)
        // So that whatever a test writes next is plainly newer than the sync.
        Thread.sleep(20)
    }

    /** What the IDE does when a sync fails: it records that, and keeps the last good model. */
    protected fun syncAndFail(root: String = rootPath) {
        val info = InternalExternalProjectInfo(GradleConstants.SYSTEM_ID, root, null)
        syncStamp = maxOf(syncStamp + 1, System.currentTimeMillis())
        info.lastImportTimestamp = syncStamp
        ProjectDataManagerImpl.getInstance().updateExternalProjectData(project, info)
        project.messageBus.syncPublisher(ProjectDataImportListener.TOPIC).onImportFailed(root, Exception("Broken on purpose"))
    }

    /** A second way to the build, as a folder next to it. */
    protected fun symlink(name: String): String {
        val link = Files.createSymbolicLink(Path.of(fixture.tempDirPath, name), Path.of(rootPath))
        LocalFileSystem.getInstance().refreshAndFindFileByNioFile(link)
        return link.toString()
    }

    fun <T> inBackground(action: suspend () -> T): T = PlatformTestUtil.waitForFuture(
        ApplicationManager.getApplication().executeOnPooledThread<T> { runBlockingMaybeCancellable { action() } },
    )
}

class SyncedModule(
    val path: String,
    val dir: String,
    val identity: String = path,
    val name: String = identity,
    val sourceSets: List<SyncedSourceSet> = emptyList(),
    /** The identities of other modules, for an IDE that is set not to make a module for each source set. */
    val dependsOn: Map<String, DependencyScope> = emptyMap(),
)

/** As in the real model, what it uses is everything on the classpath, by an ID such as `:core:main`. */
data class SyncedSourceSet(
    val name: String,
    /** What it needs itself, and what a module it needs passes on with `api`. */
    val compile: List<String> = emptyList(),
    /** What a module it needs only uses inside itself, as with `implementation`. */
    val runtime: List<String> = emptyList(),
    /** Whether its folders are marked as tests. */
    val isTestSuite: Boolean = false,
)
