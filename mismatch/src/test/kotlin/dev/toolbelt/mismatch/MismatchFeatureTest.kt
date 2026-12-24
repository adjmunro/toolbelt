package dev.toolbelt.mismatch

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import dev.toolbelt.core.FeatureBean

class MismatchFeatureTest : BasePlatformTestCase() {
    fun `test the feature is registered and on by default`() {
        assertTrue(FeatureBean.EP_NAME.extensionList.any { it.id == MismatchFeature.id })
        assertTrue(MismatchFeature.isEnabled)
    }
}
