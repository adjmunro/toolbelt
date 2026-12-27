// Not a feature: what the maps have in common, for those that draw one.

plugins {
    id("toolbelt.module")
}

dependencies {
    // The plugin that its tests run in has core's XML.
    testImplementation(project(":core"))
}

tasks.named<WriteTestPluginXml>("writeTestPluginXml") {
    // It registers nothing, so it has no XML of its own.
    includes = listOf("core")
}
