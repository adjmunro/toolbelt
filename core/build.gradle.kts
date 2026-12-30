import org.jetbrains.intellij.platform.gradle.TestFrameworkType

plugins {
    id("toolbelt.module")
    `java-test-fixtures`
}

dependencies {
    intellijPlatform {
        // For the test fixtures only. core itself must not use Java, Kotlin or Android plugin classes.
        bundledPlugins("com.intellij.java", "org.jetbrains.android")
        testFramework(TestFrameworkType.Bundled, configurationName = "testFixturesCompileOnly")
    }
}
