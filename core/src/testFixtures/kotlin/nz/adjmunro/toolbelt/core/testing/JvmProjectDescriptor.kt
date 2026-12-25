package nz.adjmunro.toolbelt.core.testing

import com.intellij.openapi.application.PathManager
import com.intellij.openapi.module.Module
import com.intellij.openapi.projectRoots.JavaSdk
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.roots.ContentEntry
import com.intellij.openapi.roots.ModifiableRootModel
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.fixtures.DefaultLightProjectDescriptor
import java.nio.file.Path

/**
 * A light project with a real JDK and the Kotlin stdlib. Without it `listOf` and `IllegalStateException`
 * do not resolve, because the installed IDE has no mock JDK. Use it in tests that need types:
 *
 * ```
 * override fun getProjectDescriptor() = JvmProjectDescriptor
 * ```
 */
object JvmProjectDescriptor : DefaultLightProjectDescriptor() {
    override fun getSdk(): Sdk = JavaSdk.getInstance().createJdk("Test JDK", System.getProperty("java.home"), false)

    override fun configureModule(module: Module, model: ModifiableRootModel, contentEntry: ContentEntry) {
        super.configureModule(module, model, contentEntry)
        val stdlib = Path.of(PathManager.getHomePath(), "plugins/Kotlin/kotlinc/lib/kotlin-stdlib.jar")
        PsiTestUtil.newLibrary("kotlin-stdlib").classesRoot(stdlib.toString()).addTo(model)
    }
}
