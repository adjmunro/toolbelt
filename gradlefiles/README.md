# Gradle files

Lists every build script in one place, labelled with its module, so you can tell all the `build.gradle.kts` files apart.

![The Gradle Files tool window. Each build script has its module's path first, such as :feature:login:api, and the file name in grey](images/list.png)

## What it does

- **One list for each build**, with no folders to open. The main build comes first, then `buildSrc` and included builds.
- **The whole build's files are at the top:** the settings script, version catalogues, the root build script and the properties files. The root script has the project's name and "root", because its path is only `:`.
- **Then the modules**, sorted by path. In a narrow window the file name goes first, and then a long path loses its start, since the end is the part that differs.
- **Then other scripts.** A convention plugin is labelled with its plugin ID. A script that others apply has its file name and folder.

Names have the colours the Project view gives them for changed, new and ignored files.

Type to jump to a module. Any part of the name will do.

![Typing "im" selects the first match and marks it in every row that has it](images/search.png)

The list is a tool window of its own, so it can sit in a [palette](../palette/README.md) next to another one.

![A palette with Gradle Files on the left and Structure on the right](images/in-a-palette.png)

## Using it

Open it with View, Tool Windows, Gradle Files, or its button on the left. It is only there in Gradle projects. The IDE's own "Gradle" tool window lists tasks, which is a different thing.

- Double click or Enter opens a file. A single click does too if you have turned on "Open Files with Single Click" or preview tabs in the IDE.
- Right-click for the IDE's usual actions for a file, such as copying its path, showing it in Finder, Git and Local History.
- "Copy Module Path" copies the Gradle path, such as `:feature:login`.
- The row of the file you are editing is selected as you move between editors, but not while you are using the list. "Always Select Opened File" in the tool window's menu turns that off, for all projects.

## How it works

[`GradleFilesReader`](src/main/kotlin/nz/adjmunro/toolbelt/gradlefiles/GradleFilesReader.kt) asks [`gradlemodel`](../gradlemodel/README.md) which builds and modules there are and finds the files of each. That needs neither the index nor a sync, so the list is there while the IDE is still indexing. It never runs Gradle.

[`GradleFilesPanel`](src/main/kotlin/nz/adjmunro/toolbelt/gradlefiles/GradleFilesPanel.kt) reads it again after a sync, an edit to a script, saved or not, and when files come or go. It waits a moment so that a branch switch counts as one change, does the reading off the EDT, and only redraws if the list is different. While the tool window is hidden it reads nothing.

[`AppliedScripts`](src/main/kotlin/nz/adjmunro/toolbelt/gradlefiles/AppliedScripts.kt) looks for scripts that others apply. If one is applied in a way it can't read, every script in the build's `gradle` folder is listed.

## Limits

- **Before the first sync, modules that a loop or a function includes are guessed** from the folders that have a build script.
- If you remove or move a module in the settings script while the IDE is closed, the list shows the old state until the next sync.
- Convention plugins are only found in `src/main/kotlin`, `src/main/groovy` and `src/main/java`.

[Back to Toolbelt](../README.md)
