# Toolbelt

One plugin for Android Studio that replaces ten others with only the features I use, and adds two of its own: zen mode and palettes. All of its code is in this repo.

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

| Feature | What it does | Where to find it |
|---|---|---|
| Rainbow brackets and indent guides | Colours brackets, tags and indent guides by depth. Can fade everything outside the caret's scope | Colours: Editor, Color Scheme |
| Git blame | Author, date and message at the end of the caret's line and in the status bar. Hold ⌥ to swap between relative and exact dates | Right-click the text |
| Diff base | Marks the files and lines you changed since the last commit, or since a commit, a branch or the parent branch in a stack. Off until you pick one | "Diff: off" in the status bar, or right-click a commit in the Git log |
| Version catalogues | Shows what `libs.x` stands for, completes TOML entries, offers newer versions, copies declarations, and runs "Why This Version?" | Gutter icons in the TOML, ⌘-click, context menu |
| Gradle project paths | Completes, checks and links `project(":x")` | As you type, and ⌘-click |
| Expect and actual | Lists `expect` declarations and their missing actuals, writes stubs, and copies the list as Markdown | Tool window and gutter icons |
| Type mismatch hints | Shows only the part of a Kotlin type that differs, at the end of the line | Hover for the full types |
| Checked exceptions | Warns about checked exceptions that Kotlin code neither catches nor declares, with fixes | ⌥⏎ on the warning |
| Bongo cat | Taps along as you type | |
| Zen mode | Only your open files. Double Esc brings the tool windows back, and hides them again | View, Appearance, "Toolbelt Zen Mode" |
| Palettes | Separate windows that hold several tool windows, with tabs | Window, Palettes, or right-click a tool window's header |

### Zen mode

- It is not the IDE's own "Zen Mode", which is next to it in the menu. That one hides line numbers and more, and has nothing like double Esc.
- Editor tabs stay unless you hide them in Settings, Toolbelt, Zen Mode. The toolbar and status bar can come back with double Esc too.
- An Esc that closes something doesn't count. In the terminal Esc belongs to the program running there, so click into the editor first or give the action a shortcut.
- A tool window that opens in the background, such as Run, stays hidden until double Esc. One that takes the focus shows.
- Palettes and floating tool windows stay where they are.
- Updating or removing Toolbelt ends zen mode. A project that was closed in zen mode may then open with its tool windows hidden. Their buttons bring them back.

### Palettes

- **Fill one:** drag a tool window in by its header or button, or right-click its header and choose "Move to Palette".
- **Join and split:** drag one floating window onto or against another, and a coloured area shows where it will land. Drag a tool window out by its header, or a tab by its label. ⇧ moves a window without joining it, and Esc cancels.
- **Hide a tool window** in a palette and its space closes up. Its shortcut brings it back to the same place.
- **Close a palette** and its tool windows go back to the main window. Window, Palettes reopens any of the last ten.

## What goes over the network

Only version catalogues. When a catalogue is open in an editor, it asks the Maven repositories your project declares which versions exist.

- **What is sent:** the library's group and name. Never credentials.
- **When:** only in projects you have trusted, and not while Gradle is in offline mode. One setting turns it off.
- **Private repositories:** it stops at the first one, so a private name isn't passed on to a public server.
- **Links:** ⌘-clicking a library opens a public website in your browser, with the library's name in the address. That includes private libraries.

"Why This Version?" runs Gradle, which uses the network as it always does.

## Known limits

- **Update checks can stay quiet.** They need a sync first, unless your settings script stops modules from declaring their own repositories. If you use your own settings plugin, the IDE can't see which repositories it adds, so there are usually no checks.
- **Unknown project paths aren't always flagged.** If the settings script adds modules in a way the plugin can't read, and it changed since the last sync, nothing is flagged.
- **`InterruptedException` is ignored by default**, because every `runBlocking` declares it. Take it off the list in Settings, Toolbelt, Checked Exceptions if you want it back.
- **Checked exceptions stay silent when in doubt.** For example, there is no warning for a lambda passed to a function that something overrides.
- **Two catalogue hints at once.** Toolbelt hides the IDE's own hint, unless you had already chosen to show it. Turn it off in Editor, Inlay Hints.

## Work on it

Each feature is a module that depends only on `core`. To remove one, delete its folder and its lines in `settings.gradle.kts`, `build.gradle.kts` and `plugin.xml`.

- [docs/FEATURES.md](docs/FEATURES.md) lists every feature that was asked for, and what is left for later.
- [docs/DESIGN.md](docs/DESIGN.md) says what each feature should do, and why.
- [docs/MODULES.md](docs/MODULES.md) has the rules for writing one.
- [docs/exceptions-deep-dive.md](docs/exceptions-deep-dive.md) explains how checked exceptions are found.

## Licence and credits

Toolbelt is free software under the [GNU GPL, version 3 or later](LICENSE), with extra permission to use it with Android Studio and JetBrains IDEs. The Bongo Cat pictures are not covered, because they aren't ours.

[NOTICE.md](NOTICE.md) has the details, and credits the plugins whose ideas Toolbelt builds on. None of their code is in here.
