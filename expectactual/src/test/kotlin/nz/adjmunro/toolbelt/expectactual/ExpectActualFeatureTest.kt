package nz.adjmunro.toolbelt.expectactual

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import nz.adjmunro.toolbelt.core.FeatureBean

class ExpectActualFeatureTest : BasePlatformTestCase() {
    fun `test the feature is registered and on by default`() {
        assertTrue(FeatureBean.EP_NAME.extensionList.any { it.id == ExpectActualFeature.id })
        assertTrue(ExpectActualFeature.isEnabled)
    }
}
