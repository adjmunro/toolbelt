import org.jetbrains.kotlin.gradle.dsl.JvmDefaultMode

plugins {
    id("toolbelt.feature")
}

dependencies {
    intellijPlatform {
        bundledPlugins(
            "org.jetbrains.kotlin",
        )
    }
}

kotlin {
    compilerOptions {
        // Without this the tool window factory gets a bridge to every method of its interface, deprecated ones too.
        jvmDefault = JvmDefaultMode.NO_COMPATIBILITY
    }
}
