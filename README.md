<img src="src/main/resources/META-INF/pluginIcon.svg" width="80" alt="A tool belt with a screwdriver, a spanner and a pencil">

# Toolbelt

[![Build](https://github.com/adjmunro/toolbelt/actions/workflows/build.yml/badge.svg?branch=main)](https://github.com/adjmunro/toolbelt/actions/workflows/build.yml)
[![Newest version](https://img.shields.io/github/v/release/adjmunro/toolbelt?label=version)](https://github.com/adjmunro/toolbelt/releases/latest)

One plugin for Android Studio that replaces ten others with only the features I use, and adds five of its own: zen mode, palettes, a list of Gradle files, a map of the Gradle modules, and a map of what a function or class connects to. All of its code is in this repo.

![A vertical map: two screens, their ViewModels, the repositories behind them, and the network and database at the end](verticalmap/images/map.png)

## Install

Toolbelt isn't on JetBrains Marketplace, so your IDE shows a notice about third-party plugins. You don't have to restart it.

### With updates

1. In Settings, Plugins, click the cog, then "Manage Plugin Repositories…".

   <img src="docs/images/repositories-menu.png" width="700" alt="The menu of the cog at the top of the Plugins page, with Manage Plugin Repositories selected">

2. Click +, add this address and click OK:

   ```
   https://github.com/adjmunro/toolbelt/releases/latest/download/updatePlugins.xml
   ```

   <img src="docs/images/repositories-dialog.png" width="500" alt="The list of plugin repositories with Toolbelt's address in it">

3. In the Marketplace tab, search for "Toolbelt" and click Install.

   <img src="docs/images/marketplace-search.png" width="700" alt="Toolbelt as the only search result, with an Install button">

4. Accept the notice, then click OK in Settings. Toolbelt only loads after that.

New versions turn up in the Installed tab, as they do for any other plugin:

<img src="docs/images/update.png" width="700" alt="Toolbelt in the Installed tab, with an Update button that goes from 0.2.0 to 0.2.1">

### From a file

This way you don't hear about new versions.

1. Download `toolbelt-….zip` from the [newest release](https://github.com/adjmunro/toolbelt/releases/latest). Don't unpack it.
2. In Settings, Plugins, click the cog, then "Install Plugin from Disk", and pick the zip.
3. Accept the notice, then click OK in Settings.

Safari may unpack it for you. Then pick the `.jar` in the `lib` folder instead.

### Plugins it replaces

If you have any of these, uninstall them, or their features show up twice.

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

## Which IDEs it works in

| IDE | Version | Features | Checked by |
|---|---|---|---|
| Android Studio | 2026.2.3 | All 14 | Every build runs all tests in it. Used on a Mac |
| Android Studio | 2026.2.1, 2026.2.2, 2026.3 | All 14 | Starting 2026.2.1 and a 2026.3 preview |
| IntelliJ IDEA | 2026.2 and newer | All 14 | Starting the newest |
| PyCharm, WebStorm and other JetBrains IDEs | 2026.2 and newer | 5: Git blame, diff base, zen mode, palettes and bongo cat | Starting the newest PyCharm and WebStorm |
| Any of them | 2026.1 and older | None, it won't install | |

"Starting" means that each build checks the plugin against that IDE's code, starts it on Linux and counts the features. Nobody has worked in those yet. The [latest build](https://github.com/adjmunro/toolbelt/actions/workflows/build.yml?query=branch%3Amain) says which of them passed.

Nine features need Kotlin and Gradle, so they stay away in an IDE without them.

It is made on a Mac and tested on Linux, and this page uses Mac keys. Windows is untested.

A few features use parts of the IDE that JetBrains may change without notice, palettes most of all. If a new IDE version breaks something, switch that feature off and [open an issue](https://github.com/adjmunro/toolbelt/issues).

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
| [Zen mode](zen/README.md) | Only your open files. Double Esc turns it on and off | View, Appearance, "Toolbelt Zen Mode" |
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

[CONTRIBUTING.md](CONTRIBUTING.md) explains how to build, test and release it.

- [CHANGELOG.md](CHANGELOG.md) says what changed in each version.
- [docs/FEATURES.md](docs/FEATURES.md) lists every feature that was asked for, and what is left for later.
- [docs/DESIGN.md](docs/DESIGN.md) says what each feature should do, and why.
- [docs/exceptions-deep-dive.md](docs/exceptions-deep-dive.md) explains how checked exceptions are found, and [docs/vertical-map-study.md](docs/vertical-map-study.md) what the vertical map rests on.

## Licence and credits

Toolbelt is free software under the [GNU GPL, version 3 or later](LICENSE), with extra permission to use it with Android Studio and JetBrains IDEs. The Bongo Cat pictures are not covered, because they aren't ours.

[NOTICE.md](NOTICE.md) has the details, and credits the plugins whose ideas Toolbelt builds on. None of their code is in here.
