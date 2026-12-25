package nz.adjmunro.toolbelt.expectactual

import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.module.ModuleManager
import org.jetbrains.kotlin.idea.facet.KotlinFacet

class SourceSetGraphTest : KmpTestCase() {
    fun `test targets are the leaves below, whatever the module is called`() {
        assertTargets("android, iosArm64, iosSimulatorArm64, jvm", ":shared commonMain")
        assertTargets("iosArm64, iosSimulatorArm64", ":shared iosMain")
        assertTargets("jvm", ":shared commonTest")
        assertTargets("android, js, jvm", ":core commonMain")
        assertTargets("android, jvm", ":core jvmCommonMain")
    }

    fun `test a shared source set with no targets on this machine needs nothing`() = assertTargets("", ":core nativeMain")

    fun `test indirect links are followed when a facet lists only its direct parents`() {
        val module = ModuleManager.getInstance(project).findModuleByName("app.shared.iosArm64Main")!!
        val settings = KotlinFacet.get(module)!!.configuration.settings
        val before = settings.dependsOnModuleNames
        settings.dependsOnModuleNames = listOf("app.shared.iosMain")
        try {
            assertTargets("android, iosArm64, iosSimulatorArm64, jvm", ":shared commonMain")
        } finally {
            settings.dependsOnModuleNames = before
        }
    }

    private fun assertTargets(expected: String, sourceSet: String) = assertEquals(
        expected,
        runReadActionBlocking {
            SourceSetGraph.get(project).sourceSets.single { it.toString() == sourceSet }.targets.map { it.targetName }.sorted().joinToString()
        },
    )
}
