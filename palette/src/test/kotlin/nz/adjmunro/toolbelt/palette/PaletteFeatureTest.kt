package nz.adjmunro.toolbelt.palette

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import nz.adjmunro.toolbelt.core.FeatureBean

class PaletteFeatureTest : BasePlatformTestCase() {
    fun `test the feature is registered and on by default`() {
        assertTrue(FeatureBean.EP_NAME.extensionList.any { it.id == PaletteFeature.id })
        assertTrue(PaletteFeature.isEnabled)
    }
}
