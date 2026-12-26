// A feature module depends on core and nothing else in the repo, except gradlemodel if it needs the Gradle modules.

plugins {
    id("toolbelt.module")
}

dependencies {
    implementation(project(":core"))
    testImplementation(testFixtures(project(":core")))
}
