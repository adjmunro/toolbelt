package dev.toolbelt.panel

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import dev.toolbelt.core.FeatureBean

class PanelFeatureTest : BasePlatformTestCase() {
    fun `test the feature is registered and on by default`() {
        assertTrue(FeatureBean.EP_NAME.extensionList.any { it.id == PanelFeature.id })
        assertTrue(PanelFeature.isEnabled)
    }
}
