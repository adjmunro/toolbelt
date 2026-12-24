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
}

tasks.test {
    val jars = fixtureLibraryJars.map { it.incoming.files }
    inputs.files(jars).withPropertyName("fixtureLibraries").withNormalizer(ClasspathNormalizer::class)
    jvmArgumentProviders.add(FixtureLibraries(jars.get()))
}

class FixtureLibraries(@get:Internal val jars: FileCollection) : CommandLineArgumentProvider {
    override fun asArguments() = listOf("-Dtoolbelt.fixture.libraries=${jars.asPath}")
}
