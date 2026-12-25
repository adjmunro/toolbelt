// One line per module. Everything else is in build-logic.

plugins {
    id("toolbelt.plugin")
}

dependencies {
    intellijPlatform {
        // Merged into the main plugin jar, so the root plugin.xml can include each module's XML.
        pluginComposedModule(implementation(project(":core")))

        pluginComposedModule(implementation(project(":brackets")))
        pluginComposedModule(implementation(project(":blame")))
        pluginComposedModule(implementation(project(":diffbase")))
        pluginComposedModule(implementation(project(":catalogs")))
        pluginComposedModule(implementation(project(":projectpaths")))
        pluginComposedModule(implementation(project(":expectactual")))
        pluginComposedModule(implementation(project(":mismatch")))
        pluginComposedModule(implementation(project(":bongocat")))
        pluginComposedModule(implementation(project(":exceptions")))
        pluginComposedModule(implementation(project(":zen")))
        pluginComposedModule(implementation(project(":palette")))
    }
}
