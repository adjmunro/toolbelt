package nz.adjmunro.toolbelt.verticalmap

import com.intellij.ide.highlighter.ModuleFileType
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.externalSystem.service.project.IdeModifiableModelsProviderImpl
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.ex.temp.TempFileSystem
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.VfsTestUtil
import com.intellij.testFramework.fixtures.DefaultLightProjectDescriptor
import com.intellij.testFramework.runInEdtAndWait
import java.nio.file.Path
import nz.adjmunro.toolbelt.core.testing.JvmProjectDescriptor
import org.jetbrains.jps.model.java.JavaSourceRootType
import org.jetbrains.kotlin.cli.common.arguments.K2JVMCompilerArguments
import org.jetbrains.kotlin.config.KotlinModuleKind
import org.jetbrains.kotlin.idea.facet.getOrCreateFacet
import org.jetbrains.kotlin.idea.facet.initializeIfNeeded
import org.jetbrains.kotlin.idea.framework.KotlinSdkType
import org.jetbrains.kotlin.platform.TargetPlatform
import org.jetbrains.kotlin.platform.jvm.JvmPlatforms
import org.jetbrains.kotlin.platform.konan.NativePlatforms

/**
 * `commonMain`, `androidMain` and `iosMain`, as a sync leaves them: modules with a Kotlin facet that links them. The first two
 * are for the JVM, because code that is also for iOS can't see the classes in a jar.
 */
object MultiplatformProjectDescriptor : DefaultLightProjectDescriptor() {
    override fun getSdk() = JvmProjectDescriptor.sdk

    override fun setUpProject(project: Project, handler: SetupHandler) {
        super.setUpProject(project, handler)
        // The Kotlin plugin adds its own SDK for modules like these, from the background. One that turns up in the middle of a
        // test counts as a leak. Here before the modules are, it has nothing left to add.
        KotlinSdkType.setUpIfNeeded()
        // The saved file system can still list folders from an earlier run.
        VfsUtil.markDirtyAndRefresh(false, true, true, root())
        WriteAction.run<Throwable> {
            addSourceSet(project, "commonMain", parent = null)
            addSourceSet(project, "androidMain", parent = "commonMain")
            addSourceSet(project, "iosMain", parent = "commonMain", NativePlatforms.unspecifiedNativePlatform)
        }
        IndexingTestUtil.waitUntilIndexesAreReady(project)
    }

    private fun addSourceSet(project: Project, name: String, parent: String?, platform: TargetPlatform = JvmPlatforms.jvm8) {
        val module = createModule(project, "${FileUtil.getTempDirectory()}/app.$name${ModuleFileType.DOT_DEFAULT_EXTENSION}")
        ModuleRootModificationUtil.updateModel(module) { model ->
            model.addContentEntry(VfsUtil.createDirectoryIfMissing(root(), name)).apply { addSourceFolder(url, JavaSourceRootType.SOURCE) }
            model.sdk = sdk
            val stdlib = Path.of(PathManager.getHomePath(), "plugins/Kotlin/kotlinc/lib/kotlin-stdlib.jar")
            PsiTestUtil.newLibrary("kotlin-stdlib-$name").classesRoot(stdlib.toString()).addTo(model)
            addSampleLibraries(model, suffix = "-$name")
        }
        if (parent != null) ModuleRootModificationUtil.addDependency(module, ModuleManager.getInstance(project).findModuleByName("app.$parent")!!)
        val models = IdeModifiableModelsProviderImpl(project)
        with(module.getOrCreateFacet(models, false).configuration.settings) {
            initializeIfNeeded(module, models.getModifiableRootModel(module), platform)
            isHmppEnabled = true
            compilerArguments = K2JVMCompilerArguments().apply { multiPlatform = true }
            dependsOnModuleNames = listOfNotNull(parent?.let { "app.$it" })
            kind = if (parent == null) KotlinModuleKind.SOURCE_SET_HOLDER else KotlinModuleKind.COMPILATION_AND_SOURCE_SET_HOLDER
        }
        models.commit()
    }

    fun root(): VirtualFile = TempFileSystem.getInstance().findFileByPath("/")!!
}

/** A shared ViewModel in common code, and what is around it on Android. */
class MultiplatformTest : VerticalMapTestCase() {
    override fun getProjectDescriptor() = MultiplatformProjectDescriptor

    // The modules of the sample bring their own facets.
    override fun addComposePlugin() = Unit

    override fun tearDown() {
        try {
            runInEdtAndWait {
                WriteAction.run<Throwable> { listOf("commonMain", "androidMain", "iosMain").forEach { name -> MultiplatformProjectDescriptor.root().findChild(name)?.children?.forEach { it.delete(this) } } }
            }
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    private val shared = """
        package app
        import kotlinx.coroutines.*
        import kotlinx.coroutines.flow.*
        import retrofit2.http.GET

        interface BookApi { @GET("books") suspend fun getBooks(): Int }
        expect class BookStore() { fun save(count: Int) }
        class BookRepository(private val api: BookApi, private val store: BookStore) {
            suspend fun load(): Int { val count = api.getBooks(); store.save(count); return count }
        }
        class SharedBooksViewModel(private val books: BookRepository, private val scope: CoroutineScope) {
            private val _state = MutableStateFlow(0)
            val state: StateFlow<Int> = _state
            init { scope.launch { _state.value = books.load() } }
        }
    """.trimIndent()

    private val android = """
        package app
        import androidx.lifecycle.ViewModel
        import kotlinx.coroutines.flow.StateFlow

        actual class BookStore { 
            private val preferences: android.content.SharedPreferences = TODO()
            actual fun save(count: Int) { preferences.edit().putString("count", "") }
        }
        class BooksViewModel(private val shared: SharedBooksViewModel) : ViewModel() { val state: StateFlow<Int> = shared.state }
        class BooksFragment(private val viewModel: BooksViewModel) : androidx.fragment.app.Fragment() { fun show() { println(viewModel.state.value) } }
    """.trimIndent()

    private val boxes = """
        boxes
        ui      app.BooksFragment : show
        vm      app.BooksViewModel : state
        vm      app.SharedBooksViewModel : _state, state
        middle  app.BookRepository : load
    """.trimIndent()

    fun `test from the screen on Android down to common code and back`() {
        val common = add("commonMain/Shared.kt", shared)
        val file = add("androidMain/Android.kt", android)
        listOf(common, file).forEach(::assertCompiles)
        assertEquals(
            """
            start: app.BooksFragment.show

            $boxes
            end     app.BookApi : getBooks
            end     app.BookStore : save

            arrows
            app.BookRepository -> app.BookApi
            app.BookRepository -> app.BookStore
            app.BooksFragment -> app.BooksViewModel
            app.BooksViewModel -> app.SharedBooksViewModel
            app.SharedBooksViewModel -> app.BookRepository
            """.lines().joinToString("\n") { it.trimStart() }.trim(),
            map(Caret(file, android.indexOf("show()"))).trim(),
        )
    }

    fun `test a shared ViewModel is still one if code for iOS alone names it`() {
        val common = add("commonMain/Shared.kt", shared)
        val file = add("androidMain/Android.kt", android)
        // The app on iOS is in Swift, and often gets everything from one such class.
        val ios = add("iosMain/Ios.kt", "package app\nclass IosBooks(val shared: SharedBooksViewModel)")
        listOf(common, file, ios).forEach(::assertCompiles)
        val expected = """
            start: app.BooksFragment.show

            $boxes
            end     app.BookApi : getBooks
            end     app.BookStore : save

            arrows
            app.BookRepository -> app.BookApi
            app.BookRepository -> app.BookStore
            app.BooksFragment -> app.BooksViewModel
            app.BooksViewModel -> app.SharedBooksViewModel
            app.SharedBooksViewModel -> app.BookRepository
            """.lines().joinToString("\n") { it.trimStart() }.trim()
        assertEquals(expected, map(Caret(file, android.indexOf("show()"))).trim())
    }

    fun `test from the actual on Android up through common code`() {
        val common = add("commonMain/Shared.kt", shared)
        val file = add("androidMain/Android.kt", android)
        listOf(common, file).forEach(::assertCompiles)
        assertEquals(
            """
            start: app.BookStore.save

            $boxes
            end     app.BookStore : save

            arrows
            app.BookRepository -> app.BookStore
            app.BooksFragment -> app.BooksViewModel
            app.BooksViewModel -> app.SharedBooksViewModel
            app.SharedBooksViewModel -> app.BookRepository
            """.lines().joinToString("\n") { it.trimStart() }.trim(),
            map(Caret(file, android.indexOf("save("))).trim(),
        )
    }

    private fun add(path: String, text: String): VirtualFile {
        lateinit var file: VirtualFile
        runInEdtAndWait { file = VfsTestUtil.createFile(MultiplatformProjectDescriptor.root(), path, text) }
        IndexingTestUtil.waitUntilIndexesAreReady(project)
        return file
    }
}
