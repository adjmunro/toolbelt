package nz.adjmunro.toolbelt

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import nz.adjmunro.toolbelt.core.FeatureBean

/** Runs with the real plugin.xml, so it catches a module that was added but never included. */
class PluginXmlTest : BasePlatformTestCase() {
    fun `test plugin xml includes every module`() {
        val modules = System.getProperty("toolbelt.features").split(",")

        assertEquals(modules, FeatureBean.EP_NAME.extensionList.map { it.id }.sorted())
    }
}
