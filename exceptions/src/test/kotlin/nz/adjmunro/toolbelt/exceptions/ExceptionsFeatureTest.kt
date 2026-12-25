package nz.adjmunro.toolbelt.exceptions

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import nz.adjmunro.toolbelt.core.FeatureBean

class ExceptionsFeatureTest : BasePlatformTestCase() {
    fun `test the feature is registered and on by default`() {
        assertTrue(FeatureBean.EP_NAME.extensionList.any { it.id == ExceptionsFeature.id })
        assertTrue(ExceptionsFeature.isEnabled)
    }
}
