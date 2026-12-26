package nz.adjmunro.toolbelt.modulemap

import com.intellij.openapi.application.readAction
import nz.adjmunro.toolbelt.core.ToolbeltSettings
import nz.adjmunro.toolbelt.gradlemodel.testing.LinkedGradleTestCase
import nz.adjmunro.toolbelt.gradlemodel.testing.SyncedModule
import nz.adjmunro.toolbelt.gradlemodel.testing.SyncedSourceSet

abstract class ModuleMapTestCase : LinkedGradleTestCase() {
    override fun tearDown() {
        try {
            ToolbeltSettings.getInstance().loadState(ToolbeltSettings.Data())
            ModuleMapSettings.getInstance().loadState(ModuleMapSettings.Data())
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    internal fun read(): ModuleMap = inBackground { readAction { readModuleMap(project) } }

    /** A Kotlin script with an `implementation` for each of [paths], and a `testImplementation` for each of [tests]. */
    protected fun script(vararg paths: String, tests: List<String> = emptyList()): String =
        paths.joinToString("\n", "dependencies {\n", "\n") { "implementation(project(\"$it\"))" } +
            tests.joinToString("\n", "", "\n}") { "testImplementation(project(\"$it\"))" }

    protected fun synced(path: String, vararg dependsOn: String) =
        SyncedModule(path, path.trim(':').replace(':', '/'), sourceSets = listOf(SyncedSourceSet("main", dependsOn.map { "$it:main" })))
}
