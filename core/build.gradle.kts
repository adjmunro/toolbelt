import org.jetbrains.intellij.platform.gradle.TestFrameworkType

plugins {
    id("toolbelt.module")
    `java-test-fixtures`
}

dependencies {
    intellijPlatform {
        // For the test fixtures only. core itself must not use Java or Kotlin plugin classes.
        bundledPlugin("com.intellij.java")
        testFramework(TestFrameworkType.Bundled, configurationName = "testFixturesCompileOnly")
    }
}
