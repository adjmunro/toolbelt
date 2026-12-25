# Toolbelt design

One plugin that replaces the third-party plugins in [PLUGINS.md](../PLUGINS.md) with only the features Adam uses. Feature numbers (1.1, 3.4) refer to the numbered list agreed on 2026-11-18. Items marked **decided 2026-12-24** were open and Claude settled them under Adam's "full control of all decisions".

## Platform

- Target: Android Studio 2026.2.3, build 262.10968.63, at `~/Applications/Android Studio.app`. `sinceBuild` is 262. Leave `untilBuild` open.
- Kotlin plugin runs in K2 mode. Declare K2 support. Use the Analysis API, never K1 descriptors.
- Plugin ID `dev.toolbelt.ide`, name "Toolbelt". The name "Rainbow Brackets" can't be used.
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
| `zen` | | asked for on 2026-12-25 |
| `panel` | | asked for on 2026-12-25 |

Rules that keep modules independent:

- A feature module depends on `core` and nothing else in the repo.
- Each module registers its extensions in its own `META-INF/toolbelt-<module>.xml`. The root `plugin.xml` includes them.
- Each feature has an on/off toggle in Settings, Tools, Toolbelt. Its own options sit on a child page the module registers itself. Toggles apply without a restart.
- Deleting a module means deleting its folder, one line in `settings.gradle.kts`, one dependency and one include.

## Rules for every feature

- Never block the EDT. PSI and index reads go in cancellable read actions. No git processes or network calls on the EDT or under a read lock.
- No network calls except the ones listed under a feature here. No telemetry.
- Public platform API where it exists. If only an internal API works, say so in a comment that names the reason.
- Respect dumb mode. Mark extensions `DumbAware` only if they really are.
- No default keyboard shortcuts. Register actions so Keymap can assign them. The one exception is the reveal key in zen mode, which only works while zen mode is on.
- Dispose listeners, highlighters and inlays with the editor or project. The plugin must load and unload without a restart where the platform allows it.

## Licences

- Rainbow Brackets, GitToolBox, Commit Spotlight, Kotlin Mismatch Hints: write from scratch. Do not open, clone or decompile them.
- CatalogLens, Gradle Version Catalogs, Expect/Actual Tracker (Apache-2.0), Gradle Project Paths, Csense (MIT): reading the source is fine. If you copy code, keep the notice in the file and add an entry to `NOTICE.md`.
- Bongo Cat: MIT per its Marketplace page. Art and code may be reused with attribution to timan1802, after vetting. The meme art has another author, so check before publishing.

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
- Not now: sorting groups, unused entries, Dependency Analysis reports, custom catalog names.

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

Adam asked for this on 2026-12-25. He dislikes hover zones, so nothing here reacts to the mouse. The details are **decided 2026-12-25**.

**What it hides**
- The tool windows docked in the main window, the strips of tool window buttons, the main toolbar, the navigation bar and the status bar. What is left is the editors, splits included, and the macOS title bar.
- Editor tabs stay, because they say which file you are in. A setting hides them too. Gutter and line numbers don't change.
- Tool windows that float, have their own window or sit in the control panel stay where they are. That is the point of using the two together.

**The reveal key**
- Caps lock on shows the hidden tool windows and their button strips, exactly as they were. Caps lock off hides them. The light says which state you are in.
- A setting swaps it for double Esc, which toggles, or for no key. "Show or Hide Tool Windows in Zen Mode" is also an action, so Keymap can give it any shortcut.
- A second setting brings back the toolbar and status bar as well. Off by default.
- Caps lock would also make everything you type into a revealed terminal or search box upper case. So while zen mode is on and caps lock is the reveal key, letters typed without ⇧ stay lower case. A setting turns that off.
- Caps lock can change while another app has the focus, so read its real state again when an IDE window becomes active.
- Hiding moves the focus back to the editor if it was in a tool window. Revealing leaves it alone.

**Tool windows that open while hidden**
- One that takes the focus shows, because you asked for it, as with ⌘1 or Find Usages.
- One that opens without the focus, such as Run when you start the app, waits for the reveal key. If that can't be done without a visible flicker, let it show and say so in the README.

**Getting in and out**
- "Toolbelt Zen Mode" in View, Appearance and in Find Action. The IDE's own "Zen Mode" is a different thing, so the names must differ.
- Leaving puts back every setting and tool window that entering changed. That must also work after a restart, after a crash while zen mode was on, when the feature is switched off, and when the plugin is removed.

## Control panel

Adam asked for this on 2026-12-25: the IDE can float tool windows, but each gets a window of its own and lining them up is a chore. The details are **decided 2026-12-25**.

- One separate window per project that holds only tool windows, no editor. Tool windows sit side by side and share the space, with dividers between them. With one visible, it fills the window.
- Get a tool window in by dragging its button or header there, as the IDE already allows between its windows, or with "Move to Control Panel" in the tool window's own menu. "Move Back to Main Window" does the reverse.
- Tabs along the top. Each tab remembers which tool windows it shows, where they sit and their proportions. Add, rename, reorder and close tabs. Actions go to the next and previous tab.
- The same tool window can be in several tabs. It moves when you switch, since the IDE only has one of each.
- Opening a tool window that is only in another tab brings that tab to the front.
- Dragging a tool window out to the main window takes it out of every tab.
- Closing the panel sends its tool windows back to where they were in the main window, hidden, with their buttons. Opening it again restores the tabs.
- The panel, its position and its tabs come back with the project. A project without a panel yet starts from the last one used anywhere.
- An empty tab says how to fill it.
- Switching the feature off or removing the plugin sends everything back to the main window. A tool window must never be lost.

## Definition of done

- Unit or fixture tests cover each feature's logic, and `./gradlew check buildPlugin verifyPlugin` passes.
- The sandbox IDE starts with the plugin and logs no exceptions from it.
- An independent review and a `test-quality` pass have run on each module, and real findings are fixed.
- `README.md` says how to build, install and turn features off, and which old plugins to uninstall.
