package nz.adjmunro.toolbelt.blame

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import nz.adjmunro.toolbelt.core.FeatureBean

class BlameFeatureTest : BasePlatformTestCase() {
    fun `test the feature is registered and on by default`() {
        assertTrue(FeatureBean.EP_NAME.extensionList.any { it.id == BlameFeature.id })
        assertTrue(BlameFeature.isEnabled)
    }
}
