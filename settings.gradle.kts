pluginManagement {
    includeBuild("build-logic")
}

rootProject.name = "toolbelt"

include(":core")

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
