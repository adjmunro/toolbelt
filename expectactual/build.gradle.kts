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
