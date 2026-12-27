# Toolbelt

One plugin for Android Studio that replaces ten others with only the features I use, and adds five of its own: zen mode, palettes, a list of Gradle files, a map of the Gradle modules, and a map of what a function or class connects to. All of its code is in this repo.

It is built for Android Studio 2026.2.3 (build 262).

## Build

You need JDK 25 and Android Studio in `~/Applications`. The build compiles and tests against that copy of Android Studio.

```zsh
./gradlew buildPlugin
```

The plugin ends up in `build/distributions/toolbelt-0.1.0.zip`. If Android Studio is somewhere else, add `-Ptoolbelt.androidStudio="/path/to/Android Studio.app"`.

To try it in a separate IDE with its own settings first:

```zsh
./gradlew runIde
```

That IDE keeps its settings in `.intellijPlatform/sandbox`, with one exception. If Google's usage statistics question comes up, the answer goes into your own `~/.android`.

To run every check, which takes a few minutes:

```zsh
./gradlew check buildPlugin verifyPlugin
```

## Install

1. In Settings, Plugins, uninstall the plugins below. If you keep one, its features show up twice.
2. In the same place, click the cog, then "Install Plugin from Disk…", and pick the zip.

| Uninstall | Toolbelt has instead |
|---|---|
| Rainbow Brackets | Rainbow brackets and indent guides |
| GitToolBox | Git blame |
| Commit Spotlight | Diff base |
| CatalogLens, Gradle Version Catalogs | Version catalogues |
| Gradle Project Paths | Gradle project paths |
| KMP Expect/Actual Tracker | Expect and actual |
| Kotlin Mismatch Hints | Type mismatch hints |
| Csense Kotlin Checked Exceptions | Checked exceptions |
| Typing Bongo Cat | Bongo cat |

After a new Android Studio version, run `verifyPlugin` against it before you rely on the plugin. A few features use parts of the IDE that JetBrains may change without notice, and comments in the code say where.

## Settings

Settings, Tools, Toolbelt has a switch for each feature. Switches apply at once, without a restart. Most features have a page of their own underneath.

No action has a keyboard shortcut by default. Search for its name in Keymap to add one.

Each feature is a module with a page of its own, which has pictures, settings, limits and how it works.

| Feature | What it does | Where to find it |
|---|---|---|
| [Rainbow brackets and indent guides](brackets/README.md) | Colours brackets, tags and indent guides by depth. Can fade everything outside the caret's scope | Colours: Editor, Color Scheme |
| [Git blame](blame/README.md) | Author, date and message at the end of the caret's line and in the status bar | Right-click the text |
| [Diff base](diffbase/README.md) | Marks the files and lines you changed since the last commit, or since a commit, a branch or the parent branch in a stack. Off until you pick one | "Diff: off" in the status bar, or right-click a commit in the Git log |
| [Version catalogues](catalogs/README.md) | Shows what `libs.x` stands for, completes and sorts TOML entries, offers newer versions, copies declarations, runs "Why This Version?", and shows what the Dependency Analysis plugin found in build scripts | Gutter icons in the TOML, ⌘-click, context menu |
| [Gradle project paths](projectpaths/README.md) | Completes, checks and links `project(":x")` | As you type, and ⌘-click |
| [Expect and actual](expectactual/README.md) | Lists `expect` declarations and their missing actuals, writes stubs, and copies the list as Markdown | Tool window and gutter icons |
| [Type mismatch hints](mismatch/README.md) | Shows only the part of a Kotlin type that differs, at the end of the line | Hover for the full types |
| [Checked exceptions](exceptions/README.md) | Warns about checked exceptions that Kotlin code neither catches nor declares, with fixes | ⌥⏎ on the warning |
| [Bongo cat](bongocat/README.md) | Taps along as you type | |
| [Zen mode](zen/README.md) | Only your open files. Double Esc brings the tool windows back, and hides them again | View, Appearance, "Toolbelt Zen Mode" |
| [Gradle files](gradlefiles/README.md) | Every build script in one list, labelled with its module | View, Tool Windows, Gradle Files |
| [Module map](modulemap/README.md) | The Gradle modules and how they depend on each other. Click one to open its build file | View, Tool Windows, Module Map |
| [Vertical map](verticalmap/README.md) | What a function or class connects to, from network and storage up to the UI. Click anything on it to open its line | Right-click in a Kotlin file, "Show Vertical Map" |
| [Palettes](palette/README.md) | Separate windows that hold several tool windows, with tabs | Window, Palettes, or right-click a tool window's header |

## What goes over the network

Only version catalogues. When a catalogue is open in an editor, it asks the Maven repositories your project declares which versions exist.

- **What is sent:** the library's group and name. Never credentials.
- **When:** only in projects you have trusted, and not while Gradle is in offline mode. One setting turns it off.
- **Private repositories:** it stops at the first one, so a private name isn't passed on to a public server.
- **Links:** ⌘-clicking a library opens a public website in your browser, with the library's name in the address. That includes private libraries.

Three things only happen when you click:

- **Release notes** may first read the library's POM from the repository its versions came from. The address of a POM has the version in it too.
- **"Why This Version?" and "Check Dependencies"** run Gradle, which uses the network as it always does.
- **"Sync to see what plugins add"** in the module map starts the IDE's own Gradle sync, which does too.

## Work on it

Each feature is a module that depends only on [`core`](core/README.md), on [`gradlemodel`](gradlemodel/README.md) if it needs to know the Gradle modules, and on [`canvas`](canvas/README.md) if it draws a map. To remove one, delete its folder and its lines in `settings.gradle.kts`, `build.gradle.kts` and `plugin.xml`.

- [docs/FEATURES.md](docs/FEATURES.md) lists every feature that was asked for, and what is left for later.
- [docs/DESIGN.md](docs/DESIGN.md) says what each feature should do, and why.
- [docs/MODULES.md](docs/MODULES.md) has the rules for writing one.
- [docs/exceptions-deep-dive.md](docs/exceptions-deep-dive.md) explains how checked exceptions are found.

## Licence and credits

Toolbelt is free software under the [GNU GPL, version 3 or later](LICENSE), with extra permission to use it with Android Studio and JetBrains IDEs. The Bongo Cat pictures are not covered, because they aren't ours.

[NOTICE.md](NOTICE.md) has the details, and credits the plugins whose ideas Toolbelt builds on. None of their code is in here.
