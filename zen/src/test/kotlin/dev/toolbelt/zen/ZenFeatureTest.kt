package dev.toolbelt.zen

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import dev.toolbelt.core.FeatureBean

class ZenFeatureTest : BasePlatformTestCase() {
    fun `test the feature is registered and on by default`() {
        assertTrue(FeatureBean.EP_NAME.extensionList.any { it.id == ZenFeature.id })
        assertTrue(ZenFeature.isEnabled)
    }
}
