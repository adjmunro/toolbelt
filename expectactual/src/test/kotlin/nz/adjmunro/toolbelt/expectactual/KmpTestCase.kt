package nz.adjmunro.toolbelt.expectactual

import com.intellij.ide.highlighter.ModuleFileType
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.externalSystem.service.project.ProjectDataManager
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.ex.temp.TempFileSystem
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiManager
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.VfsTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.testFramework.fixtures.DefaultLightProjectDescriptor
import com.intellij.testFramework.runInEdtAndWait
import nz.adjmunro.toolbelt.core.ToolbeltSettings
import nz.adjmunro.toolbelt.core.testing.JvmProjectDescriptor
import nz.adjmunro.toolbelt.core.testing.settleProjectSystem
import org.jetbrains.jps.model.java.JavaSourceRootType
import org.jetbrains.kotlin.config.KotlinModuleKind
import org.jetbrains.kotlin.idea.facet.getOrCreateFacet
import org.jetbrains.kotlin.idea.facet.initializeIfNeeded
import org.jetbrains.kotlin.idea.framework.KotlinSdkType
import org.jetbrains.kotlin.konan.target.KonanTarget
import org.jetbrains.kotlin.platform.TargetPlatform
import org.jetbrains.kotlin.platform.js.JsPlatforms
import org.jetbrains.kotlin.platform.jvm.JvmPlatforms
import org.jetbrains.kotlin.platform.konan.NativePlatforms
import org.jetbrains.kotlin.psi.KtFile
import java.nio.file.Path

/**
 * One source set, as a Gradle sync leaves it: a module of its own, with a Kotlin facet that lists every
 * source set above it, not only its direct parents.
 */
data class SourceSetSpec(
    val gradleProject: String,
    val name: String,
    val platform: TargetPlatform,
    val dependsOn: List<String> = emptyList(),
    /** The module's last name part. The old Android plugin calls androidMain "main". */
    val moduleSuffix: String = name,
    val isTest: Boolean = false,
    val isCompilation: Boolean = true,
) {
    val moduleName: String get() = "app.$gradleProject.$moduleSuffix"
    val root: String get() = "/$gradleProject/src/$name/kotlin"
}

private val jvm = JvmPlatforms.jvm8
private val js = JsPlatforms.defaultJsPlatform
private val iosArm64 = NativePlatforms.nativePlatformBySingleTarget(KonanTarget.IOS_ARM64)
private val iosSim = NativePlatforms.nativePlatformBySingleTarget(KonanTarget.IOS_SIMULATOR_ARM64)
private val ios = NativePlatforms.nativePlatformByTargets(listOf(KonanTarget.IOS_ARM64, KonanTarget.IOS_SIMULATOR_ARM64))

private fun platforms(vararg platform: TargetPlatform) = TargetPlatform(platform.flatMapTo(mutableSetOf()) { it.componentPlatforms })

/**
 * `:shared` has android, jvm, iosArm64 and iosSimulatorArm64, with iosMain in between and jvm tests.
 * `:core` has the new Android library plugin and jvm sharing jvmCommonMain, plus js.
 */
class KmpProjectDescriptor(private val sourceSets: List<SourceSetSpec>) : DefaultLightProjectDescriptor() {
    override fun getSdk() = JvmProjectDescriptor.sdk

    override fun setUpProject(project: Project, handler: SetupHandler) {
        super.setUpProject(project, handler)
        // The Kotlin plugin adds its own SDK for modules like these, from the background. One that turns up in the middle of a
        // test counts as a leak. Here before the modules are, it has nothing left to add.
        KotlinSdkType.setUpIfNeeded()
        // The saved VFS can still list folders from an earlier run, which the temp file system has lost.
        VfsUtil.markDirtyAndRefresh(false, true, true, TempFileSystem.getInstance().findFileByPath("/")!!)
        WriteAction.run<Throwable> {
            for (spec in sourceSets) addModule(project, spec)
        }
        IndexingTestUtil.waitUntilIndexesAreReady(project)
    }

    private fun addModule(project: Project, spec: SourceSetSpec) {
        val module = createModule(project, FileUtil.getTempDirectory() + "/" + spec.moduleName + ModuleFileType.DOT_DEFAULT_EXTENSION)
        val root = createRoot(spec.root)
        ModuleRootModificationUtil.updateModel(module) { model ->
            model.sdk = sdk
            model.addContentEntry(root.parent).addSourceFolder(root, if (spec.isTest) JavaSourceRootType.TEST_SOURCE else JavaSourceRootType.SOURCE)
            val stdlib = Path.of(PathManager.getHomePath(), "plugins/Kotlin/kotlinc/lib/kotlin-stdlib.jar")
            PsiTestUtil.newLibrary("kotlin-stdlib-${spec.moduleName}").classesRoot(stdlib.toString()).addTo(model)
        }
        val moduleManager = ModuleManager.getInstance(project)
        for (name in spec.dependsOn) {
            ModuleRootModificationUtil.addDependency(module, moduleManager.findModuleByName("app.${spec.gradleProject}.$name")!!)
        }
        addFacet(module, spec)
    }

    private fun addFacet(module: Module, spec: SourceSetSpec) {
        val models = ProjectDataManager.getInstance().createModifiableModelsProvider(module.project)
        with(module.getOrCreateFacet(models, false).configuration.settings) {
            initializeIfNeeded(module, models.getModifiableRootModel(module), spec.platform)
            isHmppEnabled = true
            isTestModule = spec.isTest
            externalProjectId = ":${spec.gradleProject}"
            dependsOnModuleNames = spec.dependsOn.map { "app.${spec.gradleProject}.$it" }
            kind = if (spec.isCompilation) KotlinModuleKind.COMPILATION_AND_SOURCE_SET_HOLDER else KotlinModuleKind.SOURCE_SET_HOLDER
        }
        models.commit()
    }

    private fun createRoot(path: String): VirtualFile =
        VfsUtil.createDirectoryIfMissing(TempFileSystem.getInstance().findFileByPath("/")!!, path.removePrefix("/"))

    companion object {
        val KMP = KmpProjectDescriptor(
            listOf(
                SourceSetSpec("shared", "commonMain", platforms(jvm, ios), isCompilation = false),
                SourceSetSpec("shared", "iosMain", ios, listOf("commonMain"), isCompilation = false),
                SourceSetSpec("shared", "iosArm64Main", iosArm64, listOf("iosMain", "commonMain")),
                SourceSetSpec("shared", "iosSimulatorArm64Main", iosSim, listOf("iosMain", "commonMain")),
                SourceSetSpec("shared", "jvmMain", jvm, listOf("commonMain")),
                SourceSetSpec("shared", "androidMain", jvm, listOf("commonMain"), moduleSuffix = "main"),
                SourceSetSpec("shared", "commonTest", platforms(jvm, ios), isTest = true, isCompilation = false),
                SourceSetSpec("shared", "jvmTest", jvm, listOf("commonTest"), isTest = true),
                SourceSetSpec("core", "commonMain", platforms(jvm, js), isCompilation = false),
                SourceSetSpec("core", "jvmCommonMain", jvm, listOf("commonMain"), isCompilation = false),
                SourceSetSpec("core", "androidMain", jvm, listOf("jvmCommonMain", "commonMain")),
                SourceSetSpec("core", "jvmMain", jvm, listOf("jvmCommonMain", "commonMain")),
                SourceSetSpec("core", "jsMain", js, listOf("commonMain")),
                // No target uses it, as when its targets are switched off on this machine.
                SourceSetSpec("core", "nativeMain", ios, listOf("commonMain"), isCompilation = false),
            ),
        )
    }
}

/** A light project with real Kotlin facets. Paths are like `shared/src/iosMain/kotlin/a/Platform.kt`. */
abstract class KmpTestCase : BasePlatformTestCase() {
    override fun getProjectDescriptor() = KmpProjectDescriptor.KMP

    // The Analysis API refuses to run on the EDT, so the test body runs off it.
    override fun runInDispatchThread() = false

    override fun setUp() {
        super.setUp()
        settleProjectSystem(project)
    }

    override fun tearDown() {
        try {
            ExpectActualSettings.getInstance().loadState(ExpectActualSettings.Data())
            ToolbeltSettings.getInstance().loadState(ToolbeltSettings.Data())
            runInEdtAndWait {
                WriteAction.run<Throwable> {
                    val root = TempFileSystem.getInstance().findFileByPath("/")!!
                    for (project in listOf("shared", "core")) {
                        root.findFileByRelativePath("$project/src")?.children.orEmpty().forEach { sourceSet ->
                            sourceSet.findChild("kotlin")?.children.orEmpty().forEach { it.delete(this) }
                        }
                    }
                }
            }
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    /** `shared/iosMain/a/Platform.kt` */
    protected fun addFile(path: String, text: String, wait: Boolean = true): VirtualFile {
        lateinit var file: VirtualFile
        runInEdtAndWait {
            file = VfsTestUtil.createFile(TempFileSystem.getInstance().findFileByPath("/")!!, fullPath(path), text)
            PsiDocumentManager.getInstance(project).commitAllDocuments()
        }
        if (wait) IndexingTestUtil.waitUntilIndexesAreReady(project)
        return file
    }

    protected fun findFile(path: String): VirtualFile? = TempFileSystem.getInstance().findFileByPath("/" + fullPath(path))

    protected fun textOf(path: String): String {
        val file = findFile(path) ?: error("no $path")
        return runReadActionBlocking { PsiManager.getInstance(project).findFile(file)!!.text }
    }

    protected fun psi(file: VirtualFile): KtFile = PsiManager.getInstance(project).findFile(file) as KtFile

    protected fun edit(file: VirtualFile, change: (String) -> String) = runInEdtAndWait {
        val document = FileDocumentManager.getInstance().getDocument(file)!!
        WriteCommandAction.runWriteCommandAction(project) {
            document.setText(change(document.text))
            PsiDocumentManager.getInstance(project).commitDocument(document)
        }
    }

    protected fun withSettings(change: ExpectActualSettings.() -> Unit, action: () -> Unit) {
        val settings = ExpectActualSettings.getInstance()
        val before = settings.state
        settings.change()
        try {
            action()
        } finally {
            settings.loadState(before)
        }
    }

    private fun fullPath(path: String): String {
        val (gradleProject, sourceSet, rest) = path.split("/", limit = 3)
        return "$gradleProject/src/$sourceSet/kotlin/$rest"
    }
}

/** `android=PRESENT, jvm=MISSING` */
internal fun ExpectRow.summary(): String = cells.entries.sortedBy { it.key }.joinToString { "${it.key}=${it.value.state}" }
