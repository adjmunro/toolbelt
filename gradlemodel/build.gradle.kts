import org.jetbrains.intellij.platform.gradle.TestFrameworkType

// Not a feature: which Gradle builds and modules a project has, for the features that need to know.

plugins {
    id("toolbelt.module")
    `java-test-fixtures`
}

dependencies {
    // The plugin that its tests run in has core's XML too.
    testImplementation(project(":core"))
    testFixturesImplementation(testFixtures(project(":core")))
    testFixturesCompileOnly(libs.junit)
    intellijPlatform {
        bundledPlugins(
            "com.intellij.gradle",
            "org.jetbrains.plugins.gradle",
            "org.jetbrains.kotlin",
            "org.intellij.groovy",
        )
        testFramework(TestFrameworkType.Bundled, configurationName = "testFixturesCompileOnly")
    }
}
