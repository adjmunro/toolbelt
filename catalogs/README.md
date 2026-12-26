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

**"Why This Version?"** explains a version that isn't the one you declared. Click "resolved 3.6.0" or use the context menu. It runs Gradle's `dependencyInsight` and shows the answer in the Run tool window. If several modules got another version, it asks which one you mean.

![The Run tool window. Gradle chose okio 3.6.0 over 3.2.0 because okhttp 4.12.0 needs it](images/why-this-version.png)

**In build scripts**, Kotlin and Groovy, a hint shows what each `libs.x` stands for. Click it to go to the entry.

![A Gradle script. Each libs accessor is followed by the library and version it stands for](images/script-hints.png)

## Using it

Right-click an entry in the catalogue for its actions. The first two are also on ⌥⏎.

- Copy Dependency Declaration
- Copy Dependency Coordinates
- Why This Version?

None has a shortcut. You can give them one in Keymap.

The options are in Settings, Tools, Toolbelt, Version Catalogues.

| Setting | Default |
|---|---|
| Show what each catalogue accessor points to | On |
| Complete coordinates, plugin IDs and versions | On |
| Show resolved versions that differ from the declared ones | On |
| Offer to copy the dependency declaration | On |
| Open libraries with Cmd-click in | On, Maven Central |
| Mark versions that have a newer release | On |
| Offer pre-releases for stable versions too | Off |
| Allow network access | On |

## How it works

**Newer versions.** [`DeclaredRepositories`](src/main/kotlin/nz/adjmunro/toolbelt/catalogs/DeclaredRepositories.kt) works out which repositories Gradle would use, from the settings script and the last sync. [`VersionLookup`](src/main/kotlin/nz/adjmunro/toolbelt/catalogs/VersionLookup.kt) asks them in the project's order, in the background, for a catalogue that is open in an editor. [`MavenClient`](src/main/kotlin/nz/adjmunro/toolbelt/catalogs/MavenClient.kt) makes every request and keeps the answers on disk. When it isn't clear that a version is safe to offer, there is no arrow. For example, Kotlin gets none while the catalogue has a KSP version made for that exact Kotlin version. [What goes over the network](../README.md#what-goes-over-the-network) has the rules.

**Resolved versions.** [`SyncedModel`](src/main/kotlin/nz/adjmunro/toolbelt/catalogs/SyncedModel.kt) reads them from what the last Gradle sync left in the IDE. Only "Why This Version?" runs Gradle, because the model has the versions but not the reasons. After an edit to the catalogue the hints go away until the next sync, because the old model no longer matches.

**Hints in scripts.** [`ScriptHints`](src/main/kotlin/nz/adjmunro/toolbelt/catalogs/ScriptHints.kt) reads the catalogue file itself, so they also work before a sync.

## Limits

- **Update checks can stay quiet.** They need a sync first, unless your settings script stops modules from declaring their own repositories. If you use your own settings plugin, the IDE can't see which repositories it adds, so there are usually no checks.
- **Two hints at once.** Toolbelt hides the IDE's own hint for `libs.x`, unless you had already chosen to show it. Turn it off in Settings, Editor, Inlay Hints.

[Back to Toolbelt](../README.md)
