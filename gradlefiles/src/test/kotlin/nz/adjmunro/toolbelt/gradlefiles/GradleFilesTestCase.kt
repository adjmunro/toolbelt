package nz.adjmunro.toolbelt.gradlefiles

import nz.adjmunro.toolbelt.core.ToolbeltSettings
import nz.adjmunro.toolbelt.gradlemodel.testing.LinkedGradleTestCase

abstract class GradleFilesTestCase : LinkedGradleTestCase() {
    override fun tearDown() {
        try {
            ToolbeltSettings.getInstance().loadState(ToolbeltSettings.Data())
            GradleFilesSettings.getInstance().loadState(GradleFilesSettings.Data())
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    internal fun read(): List<BuildFiles> = inBackground { GradleFiles.getInstance(project).read() }

    /** The list as text: `# build` and its place, then `label | detail`. */
    protected fun listed(): String = read().joinToString("\n") { build ->
        (listOf("# " + listOfNotNull(build.name, build.place).joinToString(" | ")) +
            build.files.map { listOfNotNull(it.label, it.detail).joinToString(" | ") }).joinToString("\n")
    }

    protected fun assertListed(expected: String) = assertEquals(expected.trimIndent(), listed())

    protected fun assertModules(vararg expected: String) =
        assertEquals(expected.toList(), read().flatMap { it.files }.filter { it.kind == GradleFile.Kind.MODULE }.map { it.label })
}

typealias SyncedModule = nz.adjmunro.toolbelt.gradlemodel.testing.SyncedModule
