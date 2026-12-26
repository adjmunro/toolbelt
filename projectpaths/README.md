# Gradle project paths

Completes, checks and links module paths such as `project(":core:model")` in Gradle scripts.

![Typing ":tid" in project() offers :data:tides and :feature:tides](images/completion.png)

## What it does

- **Completes** paths as you type. Any part of the path will do, so `tid` finds `:data:tides`. In a settings script, `include` offers folders with a build script that aren't included yet.
- **Flags** a path that no module has, and offers the closest one that exists.
- **Links** each path to the module's build file, with ⌘-click or the icon in the gutter.

![":core:modle" is underlined, and the first fix is to change it to ":core:model"](images/unknown-path.png)

It works in Kotlin and Groovy scripts, in `project`, `findProject`, `evaluationDependsOn` and `include`. `findProject` is never flagged, because it is there to ask whether a module exists.

## Using it

There is nothing to set up, and there are no options or actions. The check is an inspection called "Unknown Gradle project path", in Settings, Editor, Inspections, Gradle. It is on by default, as a warning.

## How it works

The list of modules comes from two places. [`GradleBuilds`](src/main/kotlin/nz/adjmunro/toolbelt/projectpaths/GradleBuilds.kt) reads the model that the last Gradle sync left in the IDE. [`SettingsScript`](src/main/kotlin/nz/adjmunro/toolbelt/projectpaths/SettingsScript.kt) reads the `include` calls in the settings script without running it. So completion works before the first sync, and a module you have just included is known at once.

[`PathLiteral`](src/main/kotlin/nz/adjmunro/toolbelt/projectpaths/PathLiteral.kt) decides whether a string is really a Gradle path, since other code can have a function called `project` too. [`ScriptContext`](src/main/kotlin/nz/adjmunro/toolbelt/projectpaths/ScriptContext.kt) finds the build the script belongs to, which matters for included builds and convention plugins.

## Limits

- Nothing is flagged before a successful sync, or while one is running.
- **Unknown paths aren't always flagged.** If the settings script adds modules in a way the plugin can't read, such as a loop, and it changed since the last sync, nothing is flagged.

[Back to Toolbelt](../README.md)
