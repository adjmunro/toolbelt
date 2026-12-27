# Version catalogues

Helps with `libs.versions.toml` and the build scripts that use it.

![A version catalogue with an arrow next to each outdated version. The menu for okhttp offers to set it to 5.5.1, open the release notes or copy the dependency. The okio line ends with "resolved 3.6.0"](images/newer-version.png)

## What it does

**In the catalogue**

- An arrow in the gutter marks a version with a newer release. Click it to set that version, open the release notes or copy the declaration.
- "resolved 3.6.0" at the end of a line means that Gradle used another version than the one you declared.
- ⌘-click a library's name to open it on Maven Central or MvnRepository. Google's own libraries open on Google Maven, unless you chose MvnRepository.
- Completion offers coordinates, plugin IDs, versions and `version.ref` names. They come from the catalogue, Gradle's download cache and earlier version checks.
- "Copy Dependency Declaration" copies a line such as `implementation(libs.okio)`. If your settings script gives the catalogue another name than its file has, the line has that name after a sync.
- "Sort Catalogue Entries" sorts the entries of every table by name. With a selection, it sorts only the tables you selected something in.
- ⌘-click an entry's name, or use Find Usages, to see where it is used. The IDE finds most uses itself. In Kotlin scripts it misses versions, such as `libs.versions.okio`, and accessors that aren't a whole argument, such as `libs.okio.get()`. Toolbelt adds those, and they get the new name when you rename the entry.

**"Why This Version?"** explains a version that isn't the one you declared. Click "resolved 3.6.0" or use the context menu. It runs Gradle's `dependencyInsight` and shows the answer in the Run tool window. If several modules got another version, it asks which one you mean.

![The Run tool window. Gradle chose okio 3.6.0 over 3.2.0 because okhttp 4.12.0 needs it](images/why-this-version.png)

**In build scripts**, Kotlin and Groovy, a hint shows what each `libs.x` stands for. Click it to go to the entry.

![A Gradle script. Each libs accessor is followed by the library and version it stands for](images/script-hints.png)

**Unused, missing and misplaced dependencies.** If your project uses the [Dependency Analysis Gradle Plugin](https://github.com/autonomousapps/dependency-analysis-gradle-plugin), Toolbelt shows its findings in the build scripts, Kotlin and Groovy. Without that plugin it shows nothing.

- A dependency that isn't needed is grey. It may still be needed in another configuration that has it too.
- One in the wrong configuration has a warning on it, such as on `implementation` where it should be `api`.
- If the code uses something that only another dependency brings in, the warning is on `dependencies`.

Each has a fix on ⌥⏎ that changes only that line. "Check Dependencies" in the context menu of a script has the plugin look again. In the script at the top it looks at every module.

![The dependencies of a Gradle script. The word "dependencies" is underlined, because one is missing. The gson line is grey, because it isn't needed. The one for commons-lang has "implementation" underlined, and the first fix is "Change to 'api'"](images/dependency-findings.png)

## Using it

Right-click an entry in the catalogue for its actions. The first two are also on ⌥⏎. The last one is there wherever you click.

- Copy Dependency Declaration
- Copy Dependency Coordinates
- Why This Version?
- Sort Catalogue Entries

In a build script, there is "Check Dependencies" if the project uses the Dependency Analysis plugin.

None has a shortcut. You can give them one in Keymap.

The options are in Settings, Tools, Toolbelt, Version Catalogues.

| Setting | Default |
|---|---|
| Show what each catalogue accessor points to | On |
| Show what the Dependency Analysis plugin found | On |
| Complete coordinates, plugin IDs and versions | On |
| Show resolved versions that differ from the declared ones | On |
| Offer to copy the dependency declaration | On |
| Offer to sort the entries | On |
| Open libraries with Cmd-click in | On, Maven Central |
| Mark versions that have a newer release | On |
| Offer pre-releases for stable versions too | Off |
| Allow network access | On |

## How it works

**Newer versions.** [`DeclaredRepositories`](src/main/kotlin/nz/adjmunro/toolbelt/catalogs/DeclaredRepositories.kt) works out which repositories Gradle would use, from the settings script and the last sync. [`VersionLookup`](src/main/kotlin/nz/adjmunro/toolbelt/catalogs/VersionLookup.kt) asks them in the project's order, in the background, for a catalogue that is open in an editor. [`MavenClient`](src/main/kotlin/nz/adjmunro/toolbelt/catalogs/MavenClient.kt) makes every request and keeps the answers on disk. When it isn't clear that a version is safe to offer, there is no arrow. For example, Kotlin gets none while the catalogue has a KSP version made for that exact Kotlin version. [What goes over the network](../README.md#what-goes-over-the-network) has the rules.

**Resolved versions.** [`SyncedModel`](src/main/kotlin/nz/adjmunro/toolbelt/catalogs/SyncedModel.kt) reads them from what the last Gradle sync left in the IDE. Only "Why This Version?" runs Gradle, because the model has the versions but not the reasons. After an edit to the catalogue the hints go away until the next sync, because the old model no longer matches.

**Sorting.** [`CatalogSorter`](src/main/kotlin/nz/adjmunro/toolbelt/catalogs/SortEntries.kt) moves whole lines, so spacing, trailing comments and line endings stay as they are.

- A blank line ends a section. Entries never move from one section to another, and tables stay where they are.
- A comment right above an entry moves with it.
- A short title at the top of a section, such as `# Compose`, stays there. It counts as a title if it is one line of at most five words, without a link or a full stop at the end, and no other entry in the section has a comment.
- `-`, `_` and `.` count as the same, as they do for Gradle, and capitals make no difference.
- A catalogue with a syntax error is left alone.

**Hints in scripts.** [`ScriptHints`](src/main/kotlin/nz/adjmunro/toolbelt/catalogs/ScriptHints.kt) reads the catalogue file itself, so they also work before a sync.

**Findings.** [`DependencyReports`](src/main/kotlin/nz/adjmunro/toolbelt/catalogs/DependencyReports.kt) reads the `final-advice.json` that the plugin leaves in each module's build folder. It has the same form from version 1.33 to 3.21, and a file in another form is ignored. [`DependencyFindingsInspection`](src/main/kotlin/nz/adjmunro/toolbelt/catalogs/DependencyFindings.kt) finds the lines. Only "Check Dependencies" runs Gradle, with `projectHealth` for a module and `buildHealth` for all of them. A report is about the script as it was when Gradle started, so an edit during the run hides it.

## Limits

- **One fix hides the other findings.** A script that has changed since its report shows nothing, as the report may be wrong by then. "Fix all" in the ⌥⏎ menu and "Declare all" do several at once. For the rest, check again.
- **A run in a terminal doesn't say when it started.** Its report counts from when it was written, so a script that you changed during that run can show an old finding.
- **Findings know your scripts, not your code.** After a change to the code, they stay until the next check. Each one says when the plugin looked.
- **Some lines get no findings.** Platforms, `group: "a", name: "b"`, a loop, or a dependency that a convention plugin adds. If only part of a bundle is unused, it says so but has no fix.

- **Update checks can stay quiet.** They need a sync first, unless your settings script stops modules from declaring their own repositories. If you use your own settings plugin, the IDE can't see which repositories it adds, so there are usually no checks.
- **Two hints at once.** Toolbelt hides the IDE's own hint for `libs.x`, unless you had already chosen to show it. Turn it off in Settings, Editor, Inlay Hints.

[Back to Toolbelt](../README.md)
