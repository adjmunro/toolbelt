package dev.toolbelt.blame

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import dev.toolbelt.core.FeatureBean

class BlameFeatureTest : BasePlatformTestCase() {
    fun `test the feature is registered and on by default`() {
        assertTrue(FeatureBean.EP_NAME.extensionList.any { it.id == BlameFeature.id })
        assertTrue(BlameFeature.isEnabled)
    }
}
