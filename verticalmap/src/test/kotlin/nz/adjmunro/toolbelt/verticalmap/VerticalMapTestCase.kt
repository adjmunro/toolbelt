package nz.adjmunro.toolbelt.verticalmap

import com.intellij.openapi.application.PathManager
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.externalSystem.service.project.IdeModifiableModelsProviderImpl
import com.intellij.openapi.module.Module
import com.intellij.openapi.progress.runBlockingMaybeCancellable
import com.intellij.openapi.roots.ContentEntry
import com.intellij.openapi.roots.ModifiableRootModel
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.testFramework.fixtures.DefaultLightProjectDescriptor
import com.intellij.testFramework.runInEdtAndWait
import java.io.File
import java.nio.file.Path
import java.util.zip.CRC32
import kotlin.time.Duration
import nz.adjmunro.toolbelt.core.ToolbeltSettings
import nz.adjmunro.toolbelt.core.testing.JvmProjectDescriptor
import nz.adjmunro.toolbelt.core.testing.settleProjectSystem
import nz.adjmunro.toolbelt.verticalmap.library.LIBRARIES
import nz.adjmunro.toolbelt.verticalmap.library.LibraryRule
import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.components.KaDiagnosticCheckerFilter
import org.jetbrains.kotlin.analysis.api.components.collectDiagnostics
import org.jetbrains.kotlin.analysis.api.diagnostics.KaSeverity
import org.jetbrains.kotlin.cli.common.arguments.K2JVMCompilerArguments
import org.jetbrains.kotlin.idea.facet.getOrCreateFacet
import org.jetbrains.kotlin.psi.KtFile

/** The JDK, the stdlib and coroutines, and the stand-ins for Room, Hilt, Compose and so on as a library. */
object SampleProjectDescriptor : DefaultLightProjectDescriptor() {
    override fun getSdk() = JvmProjectDescriptor.sdk

    override fun configureModule(module: Module, model: ModifiableRootModel, contentEntry: ContentEntry) {
        JvmProjectDescriptor.configureModule(module, model, contentEntry)
        addSampleLibraries(model)
    }
}

/** [suffix] is for a project with several modules, as no two libraries can have the same name. */
fun addSampleLibraries(model: ModifiableRootModel, suffix: String = "") {
    for (jar in listOf(System.getProperty("toolbelt.sample.coroutines"), versioned(System.getProperty("toolbelt.sample.standIns")))) {
        PsiTestUtil.newLibrary(File(jar).name + suffix).classesRoot(jar).addTo(model)
    }
}

/** The test IDE keeps its index between runs and doesn't notice a new version of a jar, so each gets a folder of its own. */
private fun versioned(jar: String): String {
    val bytes = File(jar).readBytes()
    val copy = File(System.getProperty("toolbelt.sample.folder"), "${CRC32().apply { update(bytes) }.value}/${File(jar).name}")
    if (!copy.exists()) copy.apply { parentFile.mkdirs() }.writeBytes(bytes)
    return copy.path
}

/** Draws maps of small made-up apps for a lending library and compares them as text. */
abstract class VerticalMapTestCase : BasePlatformTestCase() {
    override fun getProjectDescriptor(): DefaultLightProjectDescriptor = SampleProjectDescriptor

    // The Analysis API refuses to run on the EDT, so the test body runs off it.
    override fun runInDispatchThread() = false

    override fun setUp() {
        super.setUp()
        settleProjectSystem(project)
        addComposePlugin()
    }

    /** As in a real app. Without the compiler plugin, a block of a composable has a type that nobody knows. */
    protected open fun addComposePlugin() = runInEdtAndWait {
        val facet = module.getOrCreateFacet(IdeModifiableModelsProviderImpl(project), useProjectSettings = false, commitModel = true)
        facet.configuration.settings.compilerArguments = K2JVMCompilerArguments().apply { pluginClasspaths = arrayOf(COMPOSE_PLUGIN.toString()) }
    }

    override fun tearDown() {
        try {
            ToolbeltSettings.getInstance().loadState(ToolbeltSettings.Data())
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    class Caret(val file: VirtualFile, val offset: Int)

    /**
     * Adds the files in [code], each after a line like `// file: data/Books.kt`, and gives back where `<caret>` was. The
     * file's folder is its package. A sample that doesn't compile fails the test.
     */
    protected fun sample(code: String): Caret {
        var caret: Caret? = null
        val files = code.trimIndent().split(Regex("(?m)^ *// file: ")).drop(1).map { part ->
            val path = part.lineSequence().first().trim()
            val text = "package ${path.substringBeforeLast('/').replace('/', '.')}\n$IMPORTS\n" + part.substringAfter('\n')
            val offset = text.indexOf(CARET)
            val file = myFixture.addFileToProject(path, text.replace(CARET, "")).virtualFile
            if (offset >= 0) caret = Caret(file, offset)
            file
        }
        IndexingTestUtil.waitUntilIndexesAreReady(project)
        files.forEach(::assertCompiles)
        return caret ?: Caret(files.first(), 0)
    }

    @OptIn(KaExperimentalApi::class)
    protected fun assertCompiles(file: VirtualFile) = runReadActionBlocking {
        val psi = psiManager.findFile(file) as KtFile
        val errors = analyze(psi) {
            psi.collectDiagnostics(KaDiagnosticCheckerFilter.ONLY_COMMON_CHECKERS).filter { it.severity == KaSeverity.ERROR }.map { "${it.psi.text.take(80)}: ${it.defaultMessage}" }
        }
        assertEmpty("${file.path} doesn't compile", errors)
    }

    internal fun map(caret: Caret, limit: Duration? = null, libraries: List<LibraryRule> = LIBRARIES, onRead: () -> Unit = {}): String =
        runBlockingMaybeCancellable { verticalMap(project, caret.file, caret.offset, limit, libraries, onRead) }?.asText() ?: "nothing"

    protected fun check(code: String, expected: String) = assertEquals(expected.trimIndent().trim(), map(sample(code)).trim())

    protected fun find(path: String): VirtualFile = myFixture.findFileInTempDir(path)

    companion object {
        const val CARET = "<caret>"
        private val COMPOSE_PLUGIN = Path.of(PathManager.getHomePath(), "plugins/Kotlin/lib/kotlinc.compose-compiler-plugin.jar")

        /** So that the samples only show what they are about. */
        private val IMPORTS = """
            import android.app.*
            import android.content.*
            import androidx.activity.*
            import androidx.activity.compose.*
            import androidx.compose.material3.*
            import androidx.compose.runtime.*
            import androidx.compose.ui.tooling.preview.*
            import androidx.fragment.app.Fragment
            import androidx.fragment.app.viewModels
            import androidx.hilt.navigation.compose.*
            import androidx.lifecycle.*
            import androidx.lifecycle.compose.*
            import androidx.navigation.compose.*
            import androidx.room.*
            import androidx.work.*
            import javax.inject.*
            import kotlinx.coroutines.*
            import kotlinx.coroutines.flow.*
            import retrofit2.http.*
        """.trimIndent()
    }
}
