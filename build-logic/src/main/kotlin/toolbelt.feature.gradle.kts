// A feature module depends on core and nothing else in the repo.

plugins {
    id("toolbelt.module")
}

dependencies {
    implementation(project(":core"))
    testImplementation(testFixtures(project(":core")))
}
