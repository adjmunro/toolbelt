package nz.adjmunro.toolbelt.mismatch

import com.intellij.openapi.application.PathManager
import com.intellij.openapi.externalSystem.service.project.IdeModifiableModelsProviderImpl
import com.intellij.testFramework.runInEdtAndWait
import java.nio.file.Path
import org.jetbrains.kotlin.cli.common.arguments.K2JVMCompilerArguments
import org.jetbrains.kotlin.idea.facet.getOrCreateFacet
import org.jetbrains.kotlin.idea.facet.removeKotlinFacet

/** `@Composable` changes a function's type only when the Compose compiler plugin runs, so this module has it. */
class ComposeTest : MismatchTestCase() {
    override fun setUp() {
        super.setUp()
        runInEdtAndWait {
            val facet = module.getOrCreateFacet(IdeModifiableModelsProviderImpl(project), useProjectSettings = false, commitModel = true)
            facet.configuration.settings.compilerArguments =
                K2JVMCompilerArguments().apply { pluginClasspaths = arrayOf(COMPOSE_PLUGIN.toString()) }
        }
        myFixture.addFileToProject(
            "androidx/compose/runtime/Composable.kt",
            """
            package androidx.compose.runtime
            @Target(AnnotationTarget.FUNCTION, AnnotationTarget.TYPE, AnnotationTarget.TYPE_PARAMETER, AnnotationTarget.PROPERTY_GETTER)
            annotation class Composable
            """.trimIndent(),
        )
    }

    override fun tearDown() {
        try {
            // The next test class gets the same module.
            runInEdtAndWait { module.removeKotlinFacet(IdeModifiableModelsProviderImpl(project), commitModel = true) }
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    fun `test Composable functions`() = check(
        """
        import androidx.compose.runtime.Composable
        fun a(x: @Composable () -> Unit) { val y: () -> Unit = x } ⟹ needs non-@Composable function
        fun b(x: () -> Unit) { val y: @Composable () -> Unit = x } ⟹ needs @Composable function
        fun c(x: @Composable (Int) -> Unit) { val y: @Composable (String) -> Unit = x } ⟹ (needs String got Int) -> …
        fun d(x: @Composable () -> Unit) { val y: Int = x } ⟹ needs Int, got @Composable () -> Unit
        """,
    )

    private companion object {
        val COMPOSE_PLUGIN: Path = Path.of(PathManager.getHomePath(), "plugins/Kotlin/lib/kotlinc.compose-compiler-plugin.jar")
    }
}
