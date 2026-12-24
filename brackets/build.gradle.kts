plugins {
    id("toolbelt.feature")
}

dependencies {
    intellijPlatform {
        bundledPlugins(
            "org.jetbrains.kotlin",
            "com.intellij.java",
            "org.intellij.groovy",
            "org.toml.lang",
            "org.jetbrains.plugins.yaml",
            "com.intellij.modules.json",
        )
    }
}
