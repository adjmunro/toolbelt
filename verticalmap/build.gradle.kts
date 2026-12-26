plugins {
    id("toolbelt.feature")
}

// Stand-ins for Room, Hilt, Compose and so on, with only the declarations the samples use. They have to be a jar,
// because code of a library and code of the project go different ways in the search.
val standIns = sourceSets.create("standIns")
val standInsJar = tasks.register<Jar>("standInsJar") {
    from(standIns.output)
    archiveClassifier = "stand-ins"
}
// The Kotlin and coroutines that come with the IDE.
val kotlinLibraries = files(
    listOf("kotlin-stdlib.jar", "kotlinx-coroutines-core-jvm.jar").map { name ->
        androidStudio.map { "$it/Contents/plugins/Kotlin/kotlinc/lib/$name" }
    },
)

dependencies {
    implementation(project(":gradlemodel"))
    testImplementation(testFixtures(project(":gradlemodel")))
    "standInsCompileOnly"(kotlinLibraries)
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

tasks.test {
    jvmArgumentProviders.add(SampleLibraries(files(standInsJar, kotlinLibraries.filter { "coroutines" in it.name })))
}

class SampleLibraries(@get:Classpath val jars: FileCollection) : CommandLineArgumentProvider {
    override fun asArguments() = listOf("-Dtoolbelt.sample.libraries=${jars.asPath}")
}
