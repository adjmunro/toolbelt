// Not a feature: which Gradle builds and modules a project has, for the features that need to know. It has no XML of
// its own, so a feature that uses it declares the plugins below in its own.

plugins {
    id("toolbelt.base")
}

dependencies {
    intellijPlatform {
        bundledPlugins(
            "com.intellij.gradle",
            "org.jetbrains.plugins.gradle",
            "org.jetbrains.kotlin",
            "org.intellij.groovy",
        )
    }
}
