package nz.adjmunro.toolbelt.brackets

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import nz.adjmunro.toolbelt.core.FeatureBean

class BracketsFeatureTest : BasePlatformTestCase() {
    fun `test the feature is registered and on by default`() {
        assertTrue(FeatureBean.EP_NAME.extensionList.any { it.id == BracketsFeature.id })
        assertTrue(BracketsFeature.isEnabled)
    }
}
