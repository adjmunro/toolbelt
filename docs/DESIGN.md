# Toolbelt design

One plugin that replaces the third-party plugins credited in [NOTICE.md](../NOTICE.md) with only the features Adam uses. Feature numbers (1.1, 3.4) refer to [FEATURES.md](FEATURES.md). Items marked **decided 2026-12-24** were open and Claude settled them under Adam's "full control of all decisions".

## Platform

- Target: Android Studio 2026.2.3, build 262.10968.63, at `~/Applications/Android Studio.app`. `sinceBuild` is 262. Leave `untilBuild` open.
- Kotlin plugin runs in K2 mode. Declare K2 support. Use the Analysis API, never K1 descriptors.
- Plugin ID `nz.adjmunro.toolbelt`, name "Toolbelt". The name "Rainbow Brackets" can't be used.
- Kotlin, IntelliJ Platform Gradle Plugin 2.x.
- Not published anywhere. Install from disk with the zip from `buildPlugin`.

## Repo layout

One Gradle repo, one module per feature, built into one plugin.

| Module | Replaces | Numbers |
|---|---|---|
| `core` | | settings parent page, feature toggles, shared helpers |
| `brackets` | Rainbow Brackets | 1.1 to 1.6 |
| `blame` | GitToolBox | 2.1, 2.4, 2.5 |
| `diffbase` | Commit Spotlight | 3.1 to 3.18 |
| `catalogs` | CatalogLens, Gradle Version Catalogs | 4.1, 4.2, 4.4, 4.5, 5.3, inlay hints |
| `projectpaths` | Gradle Project Paths | 6.1 to 6.3 |
| `expectactual` | KMP Expect/Actual Tracker | 7.1 to 7.4 |
| `mismatch` | Kotlin Mismatch Hints | 9.1 |
| `bongocat` | Typing Bongo Cat | 10.1 |
| `exceptions` | Csense checked exceptions | 8.1 to 8.4 |
| `zen` | | 11.1, 11.2 |
| `palette` | | 12.1 to 12.4 |
| `gradlefiles` | | 13.1, 13.2 |
| `modulemap` | | 14.1 to 14.4 |
| `verticalmap` | | 15.1 to 15.5 |
| `gradlemodel` | | shared, not a feature: which Gradle builds and modules there are, and how they depend on each other |
| `canvas` | | shared, not a feature: moving, zooming, selecting and painting for whatever draws a map |

Rules that keep modules independent:

- A feature module depends on `core` and nothing else in the repo. There are two exceptions: `gradlemodel`, for those that need the Gradle modules, and `canvas`, for those that draw a map. **decided 2026-12-26 and 2026-12-27**
- Each module registers its extensions in its own `META-INF/toolbelt-<module>.xml`. The root `plugin.xml` includes them.
- Each feature has an on/off toggle in Settings, Tools, Toolbelt. Its own options sit on a child page the module registers itself. Toggles apply without a restart.
- Deleting a module means deleting its folder, one line in `settings.gradle.kts`, one dependency and one include.

## Rules for every feature

- Never block the EDT. PSI and index reads go in cancellable read actions. No git processes or network calls on the EDT or under a read lock.
- No network calls except the ones listed under a feature here. No telemetry.
- Public platform API where it exists. If only an internal API works, say so in a comment that names the reason.
- Respect dumb mode. Mark extensions `DumbAware` only if they really are.
- No default keyboard shortcuts. Register actions so Keymap can assign them. The one exception is double Esc, which turns zen mode on and off. **decided 2026-12-28**
- Dispose listeners, highlighters and inlays with the editor or project. The plugin must load and unload without a restart where the platform allows it.

## Licences

- Toolbelt is GPL-3.0-or-later, with extra permission for the IDEs it runs in. Apache-2.0 and MIT code may be added to it. **decided 2026-12-25**
- Rainbow Brackets, GitToolBox, Commit Spotlight, Kotlin Mismatch Hints: write from scratch. Do not open, clone or decompile them.
- CatalogLens, Gradle Version Catalogs, Expect/Actual Tracker (Apache-2.0), Gradle Project Paths, Csense (MIT): reading the source is fine. If you copy code, keep the notice in the file and add an entry to `NOTICE.md`.
- Bongo Cat: the code is our own. The pictures are not ours, and Toolbelt's licence doesn't cover them. Adam chose to keep them. See `NOTICE.md`.

## Brackets

- Colour `()` `[]` `{}` by nesting depth. Colour `<>` by depth where the syntax tree says it is a type argument or type parameter list (Kotlin, Java, Groovy).
- Bracket tokens come from the language's lexer or PSI, so brackets in comments and strings are never coloured. Brackets inside string template expressions are.
- Languages: Kotlin, `.kts`, Groovy, Java, XML, HTML, JSON, TOML, YAML. Others are out of scope.
- XML and HTML: colour the tag delimiters and tag name by element depth. Separate toggle, on by default. **decided 2026-12-24**
- Indent guides: passive guides coloured by depth, and a stronger active guide for the caret's scope. They replace the platform's own guides while on, so the two never draw over each other.
- Restrained mode: fade brackets outside the caret's scope. Opacity slider, 0 to 100%.
- Colours are `TextAttributesKey`s on a Color Settings page, with light and dark defaults. Seven depths, then repeat.
- Large files: above a configurable size, skip rather than stall.

## Blame

- One inlay after the end of the caret's line: author, date, first line of the commit message. Uncommitted lines say so.
- Holding ⌥ swaps relative and absolute dates while held. A setting picks which is the default.
- Status bar widget of its own with the same text. Click opens the commit in the Git log.
- Context menu, top level: "Copy Commit Ref". Copies the full hash.
- Use the bundled Git plugin's annotation provider. Cache per file and revision. Map lines through unsaved edits rather than running blame again on each keystroke.

## Diff base (decided 2026-12-24)

Pick a base, and the editor and project tree show how the working tree differs from it. All comparisons are against the live document, so uncommitted and unsaved edits always count (3.7). One mental model beats a toggle.

**Bases**
- Off. The IDE behaves as normal.
- Uncommitted changes: `HEAD`.
- Commit: from the switcher or by right-clicking in the Git log, "Highlight Changes Since This Commit".
- Branch, from where I forked: merge-base of the branch and `HEAD`. The default when picking a branch.
- Branch, direct: the tip of the other branch. For parallel branches.
- Stack parent, detected: Graphite's record of the parent, then gh stack's, then the nearest local branch tip that is an ancestor of `HEAD`, then the default branch. Show which one it picked and why.

Local and remote branches are both listed. Never fetch. Re-resolve moving refs when the repository changes. An unresolvable base shows a warning in the widget, not a balloon on each change.

**Editor**
- Green background on added lines. Changed lines get a paler green line with the changed words in stronger green.
- Deleted lines, and the old version of changed lines, appear as red ghost lines above. Toggle, on by default.
- Marks on the scrollbar.
- The IDE's own gutter markers stay as they are, against `HEAD`. That way you see both at once: background means "differs from the base", gutter means "not committed yet".
- Next and previous difference actions.

**Project tree**
- Colour changed files against the base with a node decorator. It overrides the VCS colour while a base is active, and folders containing changes get a tint.
- Deleted files appear as red ghost entries under their old folder. Opening one shows the base version read-only. Toggle, on by default.

**Control**
- Status bar widget with the base's name and the switcher popup.
- The base is remembered per branch, so switching branches restores it.
- Actions to toggle on and off, switch base, and go to the next or previous difference.

## Catalogs

- In the TOML: Cmd-click a library opens Maven Central or MvnRepository (setting). Must not break the IDE's own navigation on version refs.
- `[versions]` gutter: newer version available, link to release notes, one click to set the version. Never offer a version that would break the build, such as KSP for another Kotlin version. When unsure, offer nothing.
- Network rules for that gutter. **decided 2026-12-25 after review**
  - Ask only the repositories the project declares, in its own order and with its own content filters, as Gradle would. No public repository is added on top. Plugins use the plugin portal only when Gradle would.
  - If the plugin can't read the repositories, send nothing until a sync says what they are.
  - Send nothing before the user trusts the project. Send no credentials, and never store or log them.
  - Only for a catalogue open in an editor. Off the EDT, cached, with a deadline. A setting turns it off.
  - A POM is read only when the user clicks release notes.
- Resolved-version inlay in the TOML when Gradle resolved something different, with "why this version?". Read from the synced Gradle model where possible. Running Gradle needs a user click.
- "Copy Dependency Declaration" in the editor's context menu, on Alt+Enter and in the gutter popup. The context menu entry is what makes it discoverable. **decided 2026-12-24**
- In build scripts (`.kts` and Groovy): inlay after a `libs.*` accessor with the coordinates and version it points to. Bundles and plugins too. Read from the TOML as declared.
- TOML completion: version refs, library refs in bundles, groups and artifacts where a local or cached source has them.
- Not now: flagging unused entries. The IDE does that.

The rest was left for later and planned on 2026-12-27, when Adam asked for everything on the list. **decided 2026-12-27**

**Sorting (4.3)**
- "Sort Catalogue Entries", in the context menu of a catalogue. It sorts the entries by name, inside each section, in every table. With a selection, only in the tables it touches. One undo takes it back.
- A blank line ends a section. Sections stay in the order they are in, and nothing moves from one to another.
- A comment directly above an entry moves with it. A comment at the top of a section is its heading and stays there only if it is one line of at most five words, without a full stop at the end and without a link, and no other entry in that section has a comment. Otherwise it moves with its entry.
- Every byte that isn't moved stays as it was: spacing, trailing comments, line endings. A file with a syntax error isn't touched.

**Jumping between the catalogue and the scripts (5.1)**
- First see what Android Studio does by itself in a synced project: ⌘-click on `libs.x` in a Kotlin and a Groovy script, and ⌘-click or Find Usages on an entry in the TOML. Build only what is missing.
- It does nearly all of it, seen in a synced project on 2026-12-27. From a script to the catalogue nothing is missing. The other way, it finds a use in a Kotlin script only if the accessor is a whole argument, and never a version. So Toolbelt adds `libs.versions.x` and `libs.x.get()` to the search.

**Findings of the Dependency Analysis Gradle Plugin (5.2)**
- For projects that use that plugin already. Toolbelt doesn't add it, and does nothing without it.
- It reads the reports the plugin has written, and marks the lines in the build scripts: a dependency that isn't used, one that should be `api` or `implementation`, and on the `dependencies` block, one that is used without being declared. Each has a quick fix.
- "Check Dependencies" runs the plugin's own task, and only on a click, as with "Why This Version?".
- A script that changed after its report shows nothing for it, because the report may be wrong by then.

**Other catalogue names (5.4)**
- "Copy Dependency Declaration" uses the name that the synced project gives the catalogue, as the hints in scripts do. Before a sync, it takes the file's name.

## Project paths

- In `project(":…")` for Kotlin and Groovy scripts, and `include(":…")`: complete paths, flag unknown ones, Cmd-click and gutter icon to the module's build file.
- Paths come from the synced Gradle model, with the settings file as a fallback before sync. No false "unknown path" warnings while the project is unsynced.

## Expect/actual

- Tool window listing every `expect` with one column per target, filtered by name, module, and missing only.
- Copy button and an export of the filtered view as compact Markdown meant for a coding agent: declaration, file and line, missing targets.
- Inspection on an `expect` with no `actual` for a target, with a quick fix that generates the stub in the right source set.
- Gutter icons showing coverage. The IDE already has navigation icons for expect and actual, so don't repeat those.
- Account for intermediate source sets, `actual typealias`, and `@OptionalExpectation`.

## Mismatch hints

- On a Kotlin type mismatch, show an inlay at the end of the line with only the part that differs, such as `List<‹String› → ‹String?›>`.
- Cover argument, return, assignment and initialiser mismatches. Nullability-only differences get their own short form.
- Improvements on the original idea: name the generic parameter that differs, show the mismatch for function types per parameter, use short names unless two types share one, and put the full types in the tooltip. **decided 2026-12-24**

## Bongo cat

- Same cat, same art. The code must not store, log or send which keys were typed. It counts key events and nothing else.
- `docs/bongo-cat-vetting.md` records what the original does before any of it is reused.

## Checked exceptions

Follow [exceptions-deep-dive.md](exceptions-deep-dive.md), sections Design to Tests. Deferred by Adam on 2026-11-18, brought into this build on 2026-12-24 once the dive showed the false positives share one fixable cause. **decided 2026-12-24**

## Zen mode

Adam asked for this on 2026-12-25. He dislikes hover zones, so nothing here reacts to the mouse. He first suggested caps lock, then chose double Esc as a toggle. The details are **decided 2026-12-25**.

**What it hides**
- The tool windows docked in the main window, the strips of tool window buttons, the main toolbar, the navigation bar and the status bar. What is left is the editors, splits included, and the macOS title bar.
- Editor tabs stay, because they say which file you are in. A setting hides them too. Gutter and line numbers don't change.
- Tool windows that float, have their own window or sit in a palette stay where they are. That is the point of using the two together.

**Double Esc** **decided 2026-12-28**
- Twice turns zen mode on, and twice again turns it off, the same as "Toolbelt Zen Mode" in the menu. Adam pressed it to turn zen mode on, nothing happened, and he asked for a full switch.
- Each Esc still does its normal job, and both presses must have nothing at all to do. One that closed a popup, a completion list, a search bar or a selection doesn't count, nor does one that takes the focus from a tool window to the editor.
- It counts only in a project's main window, outside tool windows and terminals. Turning on also needs an open file. Leaving doesn't, or you could be stuck, so with no file open in the window it can be left from a tool window too, though never from a terminal.
- Adam uses IdeaVim, which takes every Esc in an editor. An Esc in normal mode with nothing pending counts, and one that leaves another mode or cancels anything doesn't.
- A second pair while zen mode is still being turned on calls it off.
- A setting turns it off.

**Showing the tool windows without leaving**
- "Show or Hide Tool Windows in Zen Mode" shows the hidden tool windows and their button strips, exactly as they were, and hides them again. It has no shortcut until Keymap gives it one.
- A setting brings back the toolbar and status bar as well. Off by default.
- Hiding moves the focus back to the editor if it was in a tool window. Showing leaves it alone.

**Tool windows that open while hidden**
- One that takes the focus shows, because you asked for it, as with ⌘1 or Find Usages.
- One that opens without the focus, such as Run when you start the app, waits until zen mode ends or the tool windows are shown. If that can't be done without a visible flicker, let it show and say so in the README.

**Getting in and out**
- "Toolbelt Zen Mode" in View, Appearance and in Find Action. The IDE's own "Zen Mode" is a different thing, so the names must differ.
- Entering always starts with the tool windows hidden.
- Leaving puts back every setting and tool window that entering changed. That must also work after a restart, after a crash while zen mode was on, when the feature is switched off, and when the plugin is removed.

## Palettes

Adam asked for this on 2026-12-25: the IDE can float tool windows, but each gets a window of its own and lining them up is a chore. A palette is one separate window that holds several. First called the control panel, renamed the same day when he asked for more than one. The details are **decided 2026-12-25**.

**A palette**
- Holds only tool windows, no editor. They share the space, with dividers between them, in any arrangement of splits. With one visible, it fills the window.
- Has tabs along the top. Each tab remembers which tool windows it shows, where they sit and their proportions. Add, rename, reorder and close tabs. Actions go to the next and previous tab.
- There can be several in each project.
- The same tool window can be in several tabs. It moves when you switch, since the IDE only has one of each. Opening a tool window that is only in another tab brings that tab to the front.

**Snapping and splitting, with the mouse**
- Drag any floating window onto or up against another and they become one. That covers palettes and tool windows the IDE itself floats. A preview shows where it will land: an edge puts them side by side, the middle or the tab strip adds a tab.
- Drag a tool window out by its header, or a tab out by its label. Over nothing it becomes a palette of its own. Over another palette it joins that one. Over the main window it docks there.
- Holding a modifier while dragging moves a window without snapping it.
- The menu does the same things: "Move to Palette" and "Move Back to Main Window" in the tool window's own menu, and "New Palette" in the menu bar.

**Nothing gets lost**
- A tool window dragged back to the main window leaves every tab.
- Closing a palette sends its tool windows back to where they were in the main window, hidden, with their buttons. Opening it again restores the tabs.
- Palettes, their positions and their tabs come back with the project. A project without any starts from the last arrangement used anywhere.
- An empty tab says how to fill it.
- Switching the feature off or removing the plugin sends everything back to the main window.

## Gradle files view

Adam asked for this on 2026-12-25: a file browser for only the Gradle files and `libs.versions.toml`, each `build.gradle.kts` labelled with its module so you can tell them apart. The details are **decided 2026-12-26**.

**Where it is**
- A tool window of its own, "Gradle Files", on the left. Not another mode of the Project view, so both can be open at once and it can sit in a palette. The IDE's own "Gradle" tool window lists tasks, which is a different thing.
- It is only there in projects that use Gradle.

**What it lists**
- One flat list for each build, with the main build first. Included builds and `buildSrc` follow, each under its own name. No folders to open. Type to jump to a name.
- In each build, in this order:
  1. Files for the whole build: the settings script, version catalogues, the root build script, `gradle.properties`, `local.properties`, and the wrapper and daemon properties. The root build script is labelled with the project's name and "root" in grey, not with its path, which is only `:`. There is no colon before the name, because a module can have the same one: okhttp has both a root project okhttp and a module `:okhttp`.
  2. A build script for each module, sorted by path. The label is the module's path, such as `:feature:login`, with the file name in grey after it. Custom build file names count too.
  3. Other scripts: precompiled plugins, labelled with the plugin ID they create, and scripts that others apply, labelled with their file name and folder.
- Modules without a build script are left out. So is everything under a build folder, and sample or test scripts that belong to no build.

**How it behaves**
- Double click or Enter opens the file. It follows the IDE's own setting for opening files with a single click.
- The row of the file you are editing is selected as you move between editors, without taking the focus. An option in the tool window's menu turns that off.
- Names have their version control colours, as in the Project view.
- Right-click has the IDE's own actions for a file: open in, copy path, local history, Git. Plus "Copy Module Path", which copies `:feature:login`.
- The list is right before the first sync too, from the settings script. It keeps up with syncs, edits to the settings script, and files that come and go.
- Everything slow happens off the EDT. The selection and the scroll position survive an update.

## Module map

Adam asked for this on 2026-12-25: the Gradle modules and how they depend on each other, on a canvas, where clicking a module opens its build file. The details are **decided 2026-12-26**.

**Where it is**
- A tool window of its own, "Module Map", at the bottom, so it is wide. It can sit in a palette, on another screen for instance. An editor tab would be hidden by the build file that a click opens.
- It is only there in projects that use Gradle.

**What it shows**
- A box for each module, labelled with its path, such as `:feature:login`. The root project has its name instead, and is only there if something connects to it. Boxes are tinted by the first part of the path, so `:feature` and `:core` stand apart.
- An arrow for each dependency that a build script declares, in either language: `project(":core:model")`, `projects.core.model`, and inside Kotlin Multiplatform source sets.
- A dashed arrow for one that only the last sync knows, because a convention plugin or code added it. The synced model also lists what a module gets through its dependencies. So a module has no dashed arrow to what it can get to another way, or everything would point at everything. If a plugin adds `:analytics` to both `:app` and `:feature`, and `:app` uses `:feature`, only `:feature` has one.
- Test dependencies are left out until you switch them on, and then they are dotted. They can go in circles, and never decide where a box goes.
- Modules that nothing connects are in a block of their own. A folder that is only a module because of the ones inside it is left out.
- Modules of included builds are there too, with the path the main build would use, such as `:build-logic:convention`.

**How it is laid out**
- From left to right: the app on the left, what it depends on to its right. Labels are wide and flat, so stacking them fits far more than putting them side by side.
- The order in each column keeps crossings low. The same modules always give the same map.
- Drawn by us with Swing. The IDE's own diagrams are only in the paid IntelliJ IDEA, and a graph library would be one more thing to trust.

**How it behaves**
- Click a module to select it and open its build file. The map keeps the focus. Double click or Enter goes to the editor.
- Pointing at a module, or selecting one, brings out its arrows and the modules at the other ends, and fades the rest.
- "Show Only Connected" leaves the selected module, everything it depends on and everything that depends on it, near or far.
- Drag the background or scroll to move around. ⌘ scroll or pinch to zoom where the pointer is. Buttons at the top zoom out and in, go to actual size and fit everything in, and ⌘+ and ⌘- zoom while the map has the focus. They keep the selected box where it is while its centre is in sight, and otherwise the middle, so that nobody gets lost far out. **decided 2026-12-28**
- Type to jump to a module. The arrow keys go from box to box.
- Right-click has "Open Build File", "Copy Module Path" and "Show Only Connected".
- It is right before the first sync too, from the scripts, and keeps up with edits, syncs and files that come and go. The zoom, the place and the selection survive an update.
- Everything slow happens off the EDT. 500 modules must stay smooth.

**What it needs from `gradlemodel`**
- The dependencies between modules, and a signal that something may have changed. The Gradle files view has that signal today, and will share it.

## Vertical map

Adam asked for this on 2026-12-25: pick a class or function and see everything it connects to, from network and storage up to the UI, with unrelated code left out. You can move from one to the next, and open the exact line. Drafted on 2026-12-26, built on 2026-12-27. Most rules come from 19 starting points traced through three real apps. Compared with 14 maps listed by hand, 144 boxes in all, 2 are missing and 3 are wrong. The [study](vertical-map-study.md) has the numbers, and what the IDE can and can't answer.

A sketch of what `TopicsRepository` in Google's Now in Android would give, shortened, for its prod variant:

```
UI                VIEWMODEL               DOMAIN AND DATA                           NETWORK AND STORAGE

TopicScreen ----> TopicViewModel -----------------------------> TopicsRepository --> TopicDao
                   topicUiState                             |    getTopic        |    getTopicEntity
InterestsScreen > InterestsViewModel --> GetFollowable -----+    getTopics       |    getTopicEntities
                   uiState           |   TopicsUseCase      |    syncWith        |    upsertTopics
ForYouScreen ---> ForYouViewModel ---+    invoke            |    [DataModule]    |    deleteTopics
                   onboardingUiState                        |                    |    [DaosModule]
SyncWorker -------------------------------------------------+                    |
 doWork, sync                                                                    +-> NiaNetworkDataSource
                                                                                      getTopics
                                                                                      getTopicChangeList
                                                                                      [FlavoredNetworkModule]

Data: NetworkTopic > TopicEntity > Topic
```

**Starting one**
- Right-click in the editor, "Show Vertical Map". Inside a function it starts from that function. On a class name, or between its members, it starts from the class.
- From a function in a DI module, it starts from what that provides. On a DTO or entity, it asks which of the functions that use it you mean.
- It has a tool window of its own at the bottom, like the Module Map, and can sit in a palette.
- A function is usually the better start. The central `ConferenceService` in the KotlinConf app gives 48 boxes, and its function `setFavorite` gives 8.

**What it shows**
- A box for each class, listing only the functions and properties that take part. A composable, or any other top-level function, has its own box.
- An interface shares a box with its implementation. If there are several, it is the one that the DI module provides, and the box lists the others. If that one wraps another, such as a decorator around a repository, both are on the map.
- Four parts, from left to right. A class goes in the first that fits, whatever its name or package:
  1. **UI**: composables, Activities and Fragments, and the workers and services that also start things.
  2. **ViewModel**: subclasses of `ViewModel`, and a class that one gets its state from.
  3. **Network and storage**: whatever calls such a library itself or is annotated for it, such as a DAO or an interface with `@GET` functions.
  4. **Domain and data**: the rest. It is as many columns wide as the path is long, so use cases, repositories and sources follow each other in the order they are called.
- The DI module is a label on what it provides, such as `[DataModule]`. A click opens the exact function. If one definition builds several of the boxes, each has its label. If it only passes on what another one makes, the label is the other's, and right-click has both.
- DTOs, entities and models are in a strip along the bottom. A click opens one. Those that belong together are next to each other, with a `>` where one is made from the other, or is named like it and used nearer to the UI. **decided 2026-12-27**
- A solid arrow is in the code: a call, or an interface and its implementation. A dashed one is there because a rule joined two things that never call each other, such as a worker and what enqueues it.

**What it follows**

Following everything from one function in AnkiDroid reaches 11,794 declarations, nearly the whole app. With the rules below, 13 of the 19 starts have 17 boxes or fewer. The study has [the exact wording](vertical-map-study.md#the-rules-exactly).

- It goes up from the start to what uses it, and down to what it uses. The other things that a screen or a repository does are not on the map.
- Down, it only moves towards the data, and up, only towards the UI. It ends at a screen or a worker, and at the first network or storage class. What opens a screen is listed on its box.
- Only what leads to one of those ends stays. That takes out buttons, themes and loggers.
- It follows state through a ViewModel, from whatever writes it to the screen that reads it. That also works if the state is in a base class, or if the ViewModel hands its work to a shared one.
- From a small composable that only takes `uiState`, it finds where that comes from.
- An interface leads to the implementation that DI provides, through a decorator if there is one.
- If the map reaches storage but not the network, whatever fills that table from the network joins it. A screen that reads topics then shows the sync that fetches them.
- Left out are tests, previews, generated code, modules that only tests use, and the Kotlin, Android and Compose libraries.

**When there is too much**
- Over 25 boxes, a repository that is only there because another repository asks it closes, if other ViewModels use it directly. It has a map of its own. Its box says "+12 boxes", and a click opens it.
- More than 8 screens or ViewModels fold into one box, such as "25 screens".
- If it still has more than 25 boxes, those furthest from the start close too.
- A box with more than 12 functions lists the first 10, and "14 more functions". A click shows them all. **decided 2026-12-27**
- Whatever was opened can close again from the right-click menu, the last of it first. **decided 2026-12-27**
- A map that would be too small to read if all of it was fitted in comes up at its start instead. **decided 2026-12-27**

**Getting around**
- Click a function to open its file at that line, and the map keeps the focus. Double click or Enter goes to the editor. It still finds the line after you edit the file.
- Where an interface shares a box, a click opens the implementation, and right-click has "Open Interface".
- Point at a function or select it, and its path stands out from the screen to the table. The left and right arrow keys follow it.
- "Start Here", on any function or class, draws the map from there. Back and Forward return to earlier maps.
- Moving, zooming and typing to find something work as in the Module Map. Unless the centre of a selected box is in sight, the zoom buttons keep the box the map starts at in place, if its centre is in sight below the headings. **decided 2026-12-28**

**Keeping up**
- A map is a snapshot. Once any Kotlin file changes, it says "May be out of date", and a click draws it again. Drawing one means searching the project, which shouldn't happen while you type.
- During indexing it says so and waits.
- A search that takes too long stops, and the box says "More uses. Keep looking?".

**What it can't see**
- Event buses, fragment results, what fills a key-value store such as DataStore, and what a repository only keeps in memory.
- Which server route a Ktor or Retrofit path belongs to.
- What a library without a rule does. AnkiDroid's sync is inside one, so logging in ends at its preferences and shows no network.
- Inside a Java class, Swift code that uses a shared class, or another build variant than the selected one.

**What it needs**
- A module `verticalmap` with its own layout, and a shared `canvas` for what it has in common with the Module Map. That is a second exception to the rule on what a feature may depend on, after `gradlemodel`.

**Order of work** (1 to 3 are done)
1. The search alone, without a picture, but with every rule, and the libraries that its maps need. **This decides whether the rest is worth building.** First, list by hand what belongs on six maps: `getTopics` and `TopicScreen` in Now in Android, `login`, `refreshInterface` and `deckDueTree` in AnkiDroid, and a screen in a small multiplatform sample of our own with Koin, Hilt, a shared ViewModel and a decorator. Then run it on all three, off screen. Stop and rethink if two of the six take over 10 seconds after indexing, with no time limit set, or if the wrong and missing boxes together are more than a fifth of those listed.
2. The map: columns, opening the exact line, DI labels, data classes, "Start Here", Back and Forward. From here on it is usable.
3. The rest of the libraries, and closing boxes when there are too many.
4. Perhaps later: "Leave This Out", for plumbing that no rule recognises.

**Libraries with a rule**
- Hilt and Koin, also together. Retrofit, and other interfaces annotated the same way. Ktor, Room, DataStore, SharedPreferences and WorkManager. Compose Navigation, also when its code is generated from annotations. **decided 2026-12-27**

**For Adam to decide**
- Is a snapshot all right, or should the map redraw itself when you come back to it?

## Definition of done

- Unit or fixture tests cover each feature's logic, and `./gradlew check buildPlugin verifyPlugin` passes.
- The sandbox IDE starts with the plugin and logs no exceptions from it.
- An independent review and a `test-quality` pass have run on each module, and real findings are fixed.
- `README.md` says how to build, install and turn features off, and which old plugins to uninstall.
