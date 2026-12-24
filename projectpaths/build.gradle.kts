plugins {
    id("toolbelt.feature")
}

dependencies {
    intellijPlatform {
        bundledPlugins(
            "org.toml.lang",
            "com.intellij.gradle",
            "org.jetbrains.plugins.gradle",
            "org.jetbrains.kotlin",
            "org.intellij.groovy",
        )
        // Only in tests: the Android plugin adds its own items inside Gradle strings.
        testBundledPlugin("org.jetbrains.android")
    }
}
