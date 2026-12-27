import org.jetbrains.kotlin.gradle.dsl.JvmDefaultMode

plugins {
    id("toolbelt.feature")
}

dependencies {
    implementation(project(":canvas"))
    implementation(project(":gradlemodel"))
    testImplementation(testFixtures(project(":gradlemodel")))
    intellijPlatform {
        bundledPlugins(
            "com.intellij.gradle",
            "org.jetbrains.plugins.gradle",
            "org.jetbrains.kotlin",
            "org.intellij.groovy",
        )
    }
}

tasks.named<WriteTestPluginXml>("writeTestPluginXml") {
    includes.add("gradlemodel")
}

kotlin {
    compilerOptions {
        // Without this the tool window factory gets a bridge to every method of its interface, deprecated ones too.
        jvmDefault = JvmDefaultMode.NO_COMPATIBILITY
    }
}
