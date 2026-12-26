package nz.adjmunro.toolbelt.modulemap

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import nz.adjmunro.toolbelt.core.FeatureBean

class ModuleMapFeatureTest : BasePlatformTestCase() {
    fun `test it has a toggle`() {
        assertNotNull(FeatureBean.EP_NAME.extensionList.find { it.id == ModuleMapFeature.id })
        assertTrue(ModuleMapFeature.isEnabled)
    }
}
