package nz.adjmunro.toolbelt.exceptions

import com.intellij.openapi.module.Module
import com.intellij.openapi.roots.ContentEntry
import com.intellij.openapi.roots.ModifiableRootModel
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.fixtures.DefaultLightProjectDescriptor
import java.nio.file.Files

/** Has a library with source code, in which `listOf` is an `expect` function, as it is in the real stdlib's. */
object LibrarySourcesProjectDescriptor : DefaultLightProjectDescriptor() {
    private val sources by lazy {
        val folder = Files.createTempDirectory("toolbelt-library-sources")
        Files.writeString(folder.resolve("Collections.kt"), "package kotlin.collections\n\npublic expect fun <T> listOf(element: T): List<T>\n")
        folder.toFile().apply { deleteOnExit(); listFiles()?.forEach { it.deleteOnExit() } }
    }

    override fun getSdk() = LibrariesProjectDescriptor.sdk

    override fun configureModule(module: Module, model: ModifiableRootModel, contentEntry: ContentEntry) {
        LibrariesProjectDescriptor.configureModule(module, model, contentEntry)
        PsiTestUtil.newLibrary("with-sources").sourceRoot(sources.path).addTo(model)
    }
}

class LibrarySourcesTest : CheckedExceptionsTestCase() {
    override fun getProjectDescriptor() = LibrarySourcesProjectDescriptor

    // The platform throws when it finds the `expect` of a library function in a source jar. The IDE then shows
    // an error and drops every warning in the file. Projects with Gradle Kotlin scripts have such a jar.
    fun `test a library function with an expect in a source jar`() = check(
        """
        fun f() {
            listOf(1)
            <w>io</w>()
        }
        """,
    )
}
