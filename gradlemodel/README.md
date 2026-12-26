# Gradle model

Knows which Gradle builds and modules a project has, and how the modules depend on each other. It isn't a feature. [Gradle project paths](../projectpaths/README.md), [Gradle files](../gradlefiles/README.md) and the [module map](../modulemap/README.md) share it.

[`gradleBuilds(project)`](src/main/kotlin/nz/adjmunro/toolbelt/gradlemodel/GradleBuilds.kt) returns the main build, the builds it includes and `buildSrc`, with the modules of each. It puts two sources together:

- **The last Gradle sync that worked.** [`syncedBuilds`](src/main/kotlin/nz/adjmunro/toolbelt/gradlemodel/SyncedBuilds.kt) reads what it left in the IDE. If a later sync failed, the older answer is still there and marked as stale.
- **The settings scripts as they are now.** [`SettingsScript`](src/main/kotlin/nz/adjmunro/toolbelt/gradlemodel/script/SettingsScript.kt) reads `include` and the like without running anything. So a module you have just included is known before the next sync, and one you have just removed is gone.

[`moduleDependencies(project)`](src/main/kotlin/nz/adjmunro/toolbelt/gradlemodel/GradleBuilds.kt) puts the same two sources together:

- **The build scripts as they are now.** [`BuildScript`](src/main/kotlin/nz/adjmunro/toolbelt/gradlemodel/script/BuildScript.kt) reads `project(":a")`, `projects.a` and the like, in Kotlin and Groovy, and notes whether they are for tests. Those are declared.
- **The last sync, for what the scripts don't explain.** The IDE has a module's whole classpath, so [`unexplained`](src/main/kotlin/nz/adjmunro/toolbelt/gradlemodel/Unexplained.kt) leaves out whatever a module can get to another way. That includes some of what plugins add: if one adds `:analytics` to both `:app` and `:feature`, and `:app` uses `:feature`, only the dependency of `:feature` is left. [`ModuleDependencies`](src/main/kotlin/nz/adjmunro/toolbelt/gradlemodel/ModuleDependencies.kt) remembers what the scripts said at that sync, so a dependency you have just removed doesn't come back as one that a plugin added. It does that while `rememberScripts(project)` runs. If it doesn't know what a changed script said, it leaves out what only the sync knows about that module, and `isIncomplete` is true.

[`GradleChanges`](src/main/kotlin/nz/adjmunro/toolbelt/gradlemodel/GradleChanges.kt) says when any of this may have changed. While nobody listens it does nothing.

It never runs Gradle and needs no index.

A module that uses `gradleBuilds` needs `gradlemodel` in its test IDE as well. See [`gradlefiles/build.gradle.kts`](../gradlefiles/build.gradle.kts).

[Back to Toolbelt](../README.md)
