# Gradle model

Knows which Gradle builds and modules a project has. It isn't a feature. [Gradle project paths](../projectpaths/README.md) and [Gradle files](../gradlefiles/README.md) share it.

[`gradleBuilds(project)`](src/main/kotlin/nz/adjmunro/toolbelt/gradlemodel/GradleBuilds.kt) returns the main build, the builds it includes and `buildSrc`, with the modules of each. It puts two sources together:

- **The last Gradle sync that worked.** [`syncedBuilds`](src/main/kotlin/nz/adjmunro/toolbelt/gradlemodel/SyncedBuilds.kt) reads what it left in the IDE. If a later sync failed, the older answer is still there and marked as stale.
- **The settings scripts as they are now.** [`SettingsScript`](src/main/kotlin/nz/adjmunro/toolbelt/gradlemodel/script/SettingsScript.kt) reads `include` and the like without running anything. So a module you have just included is known before the next sync, and one you have just removed is gone.

It never runs Gradle and needs no index.

A module that uses `gradleBuilds` needs `gradlemodel` in its test IDE as well. See [`gradlefiles/build.gradle.kts`](../gradlefiles/build.gradle.kts).

[Back to Toolbelt](../README.md)
