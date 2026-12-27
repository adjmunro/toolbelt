plugins {
    id("toolbelt.feature")
}

dependencies {
    implementation(project(":gradlemodel"))
    testImplementation(testFixtures(project(":gradlemodel")))
    intellijPlatform {
        bundledPlugins(
            "org.toml.lang",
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
