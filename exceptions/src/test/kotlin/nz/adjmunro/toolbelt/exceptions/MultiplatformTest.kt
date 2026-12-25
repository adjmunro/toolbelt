package nz.adjmunro.toolbelt.exceptions

import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.externalSystem.service.project.IdeModifiableModelsProviderImpl
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.rootManager
import com.intellij.openapi.roots.ContentEntry
import com.intellij.openapi.roots.ModifiableRootModel
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.roots.libraries.Library
import com.intellij.openapi.roots.libraries.LibraryTablesRegistrar
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.fixtures.DefaultLightProjectDescriptor
import com.intellij.testFramework.runInEdtAndWait
import java.io.File
import org.jetbrains.kotlin.config.IKotlinFacetSettings
import org.jetbrains.kotlin.config.KotlinModuleKind
import org.jetbrains.kotlin.idea.base.platforms.KotlinCommonLibraryKind
import org.jetbrains.kotlin.idea.facet.getOrCreateFacet
import org.jetbrains.kotlin.idea.facet.initializeIfNeeded
import org.jetbrains.kotlin.idea.framework.KotlinSdkType
import org.jetbrains.kotlin.platform.CommonPlatforms
import org.jetbrains.kotlin.platform.TargetPlatform
import org.jetbrains.kotlin.platform.jvm.JvmPlatforms
import org.jetbrains.kotlin.platform.konan.NativePlatforms

/** `src` is the JVM source set and `common` is the common one it depends on, for the JVM and Native. */
object MultiplatformProjectDescriptor : DefaultLightProjectDescriptor() {
    private const val COMMON = "common"

    override fun getSdk() = LibrariesProjectDescriptor.sdk

    override fun setUpProject(project: Project, handler: SetupHandler) {
        super.setUpProject(project, handler)
        runInEdtAndWait {
            runWriteAction {
                val jvm = ModuleManager.getInstance(project).modules.single()
                val common = createModule(project, COMMON)
                createContentEntry(common, createSourceRoot(common, COMMON))
                ModuleRootModificationUtil.addDependency(jvm, common)
                common.configure(TargetPlatform(JvmPlatforms.jvm8.componentPlatforms + NativePlatforms.unspecifiedNativePlatform.componentPlatforms)) {}
                jvm.configure(JvmPlatforms.jvm8) { dependsOnModuleNames = listOf(COMMON) }
            }
        }
    }

    override fun configureModule(module: Module, model: ModifiableRootModel, contentEntry: ContentEntry) {
        if (module.name == COMMON) {
            model.addLibraryEntry(commonStdlib(module.project))
        } else {
            LibrariesProjectDescriptor.configureModule(module, model, contentEntry)
        }
    }

    private fun commonStdlib(project: Project): Library {
        val table = LibraryTablesRegistrar.getInstance().getLibraryTable(project).modifiableModel
        val library = table.createLibrary("kotlin-stdlib-common", KotlinCommonLibraryKind)
        table.commit()
        library.modifiableModel.apply {
            addRoot(VfsUtil.getUrlForLibraryRoot(File(System.getProperty("toolbelt.fixture.commonStdlib"))), OrderRootType.CLASSES)
            commit()
        }
        return library
    }

    private fun Module.configure(platform: TargetPlatform, more: IKotlinFacetSettings.() -> Unit) {
        val models = IdeModifiableModelsProviderImpl(project)
        val settings = getOrCreateFacet(models, useProjectSettings = false).configuration.settings
        settings.initializeIfNeeded(this, null, platform)
        settings.targetPlatform = platform
        settings.kind = KotlinModuleKind.SOURCE_SET_HOLDER
        settings.isHmppEnabled = true
        settings.more()
        models.commit()
    }
}

class MultiplatformTest : CheckedExceptionsTestCase() {
    override fun getProjectDescriptor() = MultiplatformProjectDescriptor

    // The Kotlin plugin adds its own SDK for the common module from a background task. One that turns up
    // in the middle of a test counts as a leak, so add it first and take it away again.
    override fun setUp() {
        super.setUp()
        KotlinSdkType.setUpIfNeeded()
    }

    override fun tearDown() {
        try {
            KotlinSdkType.removeKotlinSdkInTests()
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    /** Puts [code] in a file of the common source set. */
    private fun common(name: String, code: String): VirtualFile = runWriteActionAndWait {
        val root = ModuleManager.getInstance(project).findModuleByName("common")!!.rootManager.sourceRoots.single()
        root.findChild(name)?.delete(this)
        root.createChildData(this, name).also { VfsUtil.saveText(it, code.trimIndent()) }
    }

    private val load = "class NetException : Exception()\n@Throws(NetException::class) expect fun load(): Int"

    fun `test common code that calls an expect function`() {
        common("load.kt", load)
        myFixture.addFileToProject("jvm.kt", "@Throws(NetException::class) actual fun load(): Int = 1")
        val code = """
            import kotlin.coroutines.cancellation.CancellationException
            class Later : IllegalStateException()
            fun a() { <w>load</w>() }
            fun b() { try { load() } catch (e: NetException) {} }
            @Throws(NetException::class) fun c() { load() }
            fun d() { throw Later() }
            fun e() { throw Error() }
            fun f() { throw CancellationException("") }
            fun g() { <w>throw Exception()</w> }
        """.trimIndent()
        myFixture.configureFromExistingVirtualFile(common("shared.kt", code.replace("<w>", "").replace("</w>", "")))
        assertEquals(code, marked())
    }

    fun `test an actual may throw what its expect declares, and its callers are warned`() {
        common("load.kt", load)
        // The actual leaves out @Throws, which only draws a compiler warning.
        check(
            """
            actual fun load(): Int { throw NetException() }
            fun a() { <w>load</w>() }
            fun b() { try { load() } catch (e: NetException) {} }
            """,
        )
    }

    fun `test a suspend function that Native compiles also declares cancellation`() {
        common("load.kt", load)
        myFixture.addFileToProject("jvm.kt", "@Throws(NetException::class) actual fun load(): Int = 1")
        myFixture.configureFromExistingVirtualFile(common("shared.kt", "suspend fun a() {\n    load()\n}"))
        myFixture.editor.caretModel.moveToOffset(warnings().single().startOffset)
        myFixture.launchAction(myFixture.findSingleIntention("Add @Throws(NetException::class) to 'a'"))
        myFixture.checkResult(
            """
            import kotlin.coroutines.cancellation.CancellationException

            @Throws(NetException::class, CancellationException::class)
            suspend fun a() {
                load()
            }
            """.trimIndent(),
        )
        assertEmpty(warnings())
    }
}
