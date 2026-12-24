// core and every feature module. The test IDE loads a small plugin.xml holding only this module and
// core, so extensions registered in META-INF/toolbelt-<module>.xml are live in fixture tests.

plugins {
    id("toolbelt.base")
}

val writeTestPluginXml = tasks.register<WriteTestPluginXml>("writeTestPluginXml") {
    includes = listOf("core", project.name).distinct()
    outputDirectory = layout.buildDirectory.dir("generated/testPluginXml")
}

sourceSets.test {
    resources.srcDir(writeTestPluginXml)
}
