package nz.adjmunro.toolbelt.diffbase

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import nz.adjmunro.toolbelt.core.FeatureBean

class DiffBaseFeatureTest : BasePlatformTestCase() {
    fun `test the feature is registered and on by default`() {
        assertTrue(FeatureBean.EP_NAME.extensionList.any { it.id == DiffBaseFeature.id })
        assertTrue(DiffBaseFeature.isEnabled)
    }
}
