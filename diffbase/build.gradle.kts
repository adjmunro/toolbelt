plugins {
    id("toolbelt.feature")
}

dependencies {
    intellijPlatform {
        bundledPlugins(
            "Git4Idea",
            // For the nodes of the Android view, which stand for several folders each.
            "org.jetbrains.android",
        )
    }
}

tasks.named<WriteTestPluginXml>("writeTestPluginXml") {
    includes.add("diffbase-android")
}
