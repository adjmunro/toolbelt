package nz.adjmunro.toolbelt.gradlefiles

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import nz.adjmunro.toolbelt.core.FeatureBean

class GradleFilesFeatureTest : BasePlatformTestCase() {
    fun `test it has a toggle`() {
        assertNotNull(FeatureBean.EP_NAME.extensionList.find { it.id == GradleFilesFeature.id })
        assertTrue(GradleFilesFeature.isEnabled)
    }
}
