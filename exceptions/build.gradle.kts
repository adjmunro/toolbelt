plugins {
    id("toolbelt.feature")
}

// Real library jars for the fixture projects the tests open. They are not on the test classpath,
// where they would clash with the IDE's own copies.
val fixtureLibraries = configurations.dependencyScope("fixtureLibraries")
val fixtureLibraryJars = configurations.resolvable("fixtureLibraryJars") {
    extendsFrom(fixtureLibraries.get())
    isTransitive = false
}

// The stdlib that common code sees, as the metadata file Gradle projects import.
val commonStdlib = configurations.dependencyScope("commonStdlib")
val commonStdlibArchive = configurations.resolvable("commonStdlibArchive") {
    extendsFrom(commonStdlib.get())
    isTransitive = false
}
val commonStdlibKlib = tasks.register<Zip>("commonStdlibKlib") {
    from(commonStdlibArchive.map { archive -> zipTree(archive.incoming.files.singleFile) }) {
        include("commonMain/**")
        eachFile { path = path.removePrefix("commonMain/") }
        includeEmptyDirs = false
    }
    archiveFileName = "kotlin-stdlib-common.klib"
    destinationDirectory = layout.buildDirectory.dir("fixtures")
}

dependencies {
    intellijPlatform {
        bundledPlugins(
            "com.intellij.java",
            "org.jetbrains.kotlin",
        )
    }
    fixtureLibraries("org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm:1.10.2")
    fixtureLibraries("com.squareup.okhttp3:okhttp:4.12.0")
    fixtureLibraries("com.squareup.okio:okio-jvm:3.6.0")
    fixtureLibraries("org.jetbrains.kotlin:kotlin-test:2.4.0")
    fixtureLibraries("junit:junit:4.13.2")
    // The stdlib depends on it, and the compiler wants it for some JDK types.
    fixtureLibraries("org.jetbrains:annotations:13.0")
    commonStdlib("org.jetbrains.kotlin:kotlin-stdlib:2.4.0:all")
}

tasks.test {
    jvmArgumentProviders.add(
        FixtureLibraries(fixtureLibraryJars.get().incoming.files, commonStdlibKlib.flatMap { it.archiveFile }),
    )
}

class FixtureLibraries(
    @get:Classpath val jars: FileCollection,
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) val commonStdlib: Provider<RegularFile>,
) : CommandLineArgumentProvider {
    override fun asArguments() = listOf(
        "-Dtoolbelt.fixture.libraries=${jars.asPath}",
        "-Dtoolbelt.fixture.commonStdlib=${commonStdlib.get().asFile}",
    )
}
