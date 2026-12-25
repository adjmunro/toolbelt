package nz.adjmunro.toolbelt.catalogs

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import nz.adjmunro.toolbelt.core.FeatureBean

class CatalogsFeatureTest : BasePlatformTestCase() {
    fun `test the feature is registered and on by default`() {
        assertTrue(FeatureBean.EP_NAME.extensionList.any { it.id == CatalogsFeature.id })
        assertTrue(CatalogsFeature.isEnabled)
    }
}
