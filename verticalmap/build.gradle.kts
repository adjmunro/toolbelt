import org.jetbrains.kotlin.gradle.dsl.JvmDefaultMode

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
    implementation(project(":canvas"))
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

kotlin {
    compilerOptions {
        // Without this the tool window factory gets a bridge to every method of its interface, deprecated ones too.
        jvmDefault = JvmDefaultMode.NO_COMPATIBILITY
    }
}

tasks.test {
    jvmArgumentProviders.add(
        SampleLibraries(standInsJar.flatMap { it.archiveFile }, kotlinLibraries.filter { "coroutines" in it.name }, layout.buildDirectory.dir("sample-libraries")),
    )
}

class SampleLibraries(
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) val standIns: Provider<RegularFile>,
    @get:Classpath val coroutines: FileCollection,
    @get:Internal val folder: Provider<Directory>,
) : CommandLineArgumentProvider {
    override fun asArguments() = listOf(
        "-Dtoolbelt.sample.standIns=${standIns.get().asFile}",
        "-Dtoolbelt.sample.coroutines=${coroutines.singleFile}",
        "-Dtoolbelt.sample.folder=${folder.get().asFile}",
    )
}
