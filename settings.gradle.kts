pluginManagement {
    includeBuild("build-logic")
}

rootProject.name = "toolbelt"

include(":core")
include(":gradlemodel")
include(":canvas")

include(":brackets")
include(":blame")
include(":diffbase")
include(":catalogs")
include(":projectpaths")
include(":expectactual")
include(":mismatch")
include(":bongocat")
include(":exceptions")
include(":zen")
include(":palette")
include(":gradlefiles")
include(":modulemap")
include(":verticalmap")
