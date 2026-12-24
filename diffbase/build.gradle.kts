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
