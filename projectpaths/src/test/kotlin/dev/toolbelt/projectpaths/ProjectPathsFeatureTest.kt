package dev.toolbelt.projectpaths

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import dev.toolbelt.core.FeatureBean

class ProjectPathsFeatureTest : BasePlatformTestCase() {
    fun `test the feature is registered and on by default`() {
        assertTrue(FeatureBean.EP_NAME.extensionList.any { it.id == ProjectPathsFeature.id })
        assertTrue(ProjectPathsFeature.isEnabled)
    }
}
