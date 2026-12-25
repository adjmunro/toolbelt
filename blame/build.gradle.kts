plugins {
    id("toolbelt.feature")
}

dependencies {
    intellijPlatform {
        bundledPlugins(
            "Git4Idea",
        )
    }
}

kotlin {
    compilerOptions {
        // Otherwise the compiler adds an override of a deprecated StatusBarWidget method to our widget.
        jvmDefault = org.jetbrains.kotlin.gradle.dsl.JvmDefaultMode.NO_COMPATIBILITY
    }
}
