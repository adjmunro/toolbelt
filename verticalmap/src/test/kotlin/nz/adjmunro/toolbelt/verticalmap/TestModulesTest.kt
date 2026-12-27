package nz.adjmunro.toolbelt.verticalmap

import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.IndexingTestUtil
import nz.adjmunro.toolbelt.core.testing.JvmProjectDescriptor
import nz.adjmunro.toolbelt.gradlemodel.testing.LinkedGradleTestCase

/** Rule 11 again: a module that only the tests of others use has its fakes in an ordinary source set. */
class TestModulesTest : LinkedGradleTestCase() {
    fun `test rule 11 - modules that only tests use`() {
        ModuleRootModificationUtil.updateModel(fixture.module) { model ->
            JvmProjectDescriptor.configureModule(fixture.module, model, model.contentEntries.single().apply { addSourceFolder(url, false) })
            addSampleLibraries(model)
        }
        write("settings.gradle.kts", """include(":data", ":app", ":fakes", ":fakes-shared")""")
        write("app/build.gradle.kts", """dependencies { implementation(project(":data")); testImplementation(project(":fakes")) }""")
        write("data/build.gradle.kts")
        write("fakes/build.gradle.kts", """dependencies { implementation(project(":data")); implementation(project(":fakes-shared")) }""")
        write("fakes-shared/build.gradle.kts", """dependencies { implementation(project(":data")) }""")
        write(
            "data/src/Books.kt",
            """
            package data
            interface BookApi { @retrofit2.http.GET("books") fun getBooks(): Int }
            interface BookRepository { fun getBooks(): Int }
            class OnlineBooks(private val api: BookApi) : BookRepository { override fun getBooks() = api.getBooks() }
            """,
        )
        write("fakes/src/FakeBooks.kt", "package fakes\nclass FakeBooks(private val api: data.BookApi) : data.BookRepository { override fun getBooks() = api.getBooks() }")
        write("fakes-shared/src/MoreFakes.kt", "package fakes\nclass EmptyBooks(private val api: data.BookApi) : data.BookRepository { override fun getBooks() = api.getBooks() }")
        write("app/src/Counter.kt", "package app\nclass Counter(private val books: data.BookRepository) { fun count() = books.getBooks() }")
        IndexingTestUtil.waitUntilIndexesAreReady(project)

        val counter: VirtualFile = file("app/src/Counter.kt")
        val offset = String(counter.contentsToByteArray()).indexOf("count()")
        assertEquals(
            """
            start: app.Counter.count

            boxes
            middle  app.Counter : count
            middle  data.OnlineBooks (data.BookRepository) : getBooks
            end     data.BookApi : getBooks

            arrows
            app.Counter -> data.OnlineBooks
            data.OnlineBooks -> data.BookApi
            """.trimIndent(),
            inBackground { verticalMap(project, counter, offset, limit = null) }?.asText()?.trim(),
        )
    }
}
