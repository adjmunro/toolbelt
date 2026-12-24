package dev.toolbelt.bongocat

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import dev.toolbelt.core.FeatureBean

class BongoCatFeatureTest : BasePlatformTestCase() {
    fun `test the feature is registered and on by default`() {
        assertTrue(FeatureBean.EP_NAME.extensionList.any { it.id == BongoCatFeature.id })
        assertTrue(BongoCatFeature.isEnabled)
    }
}
