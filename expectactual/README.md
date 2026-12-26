# Expect and actual

Lists the `expect` declarations of a Kotlin Multiplatform project, shows which targets lack an `actual`, and writes the stubs.

![The Expect/Actual tool window. Each row is a declaration, and each target has a column with a tick, a warning or an error](images/tool-window.png)

## What it does

**The tool window** has a row for each `expect` and a column for each target.

| Icon | Meaning |
|---|---|
| Tick | The target has an `actual` |
| Red mark | It has none |
| Yellow triangle | The class is there but lacks a member, which then has a row of its own |
| "optional" | It needs none |

Filter by name or module, or show only what is missing. Click a tick or a triangle to open the `actual`. Double-click a row to open the `expect`.

**In the editor**, a ring in the gutter fills up with the share of targets that are covered. Click it to find the declaration in the tool window. ⌥⏎ on an `expect` that misses some offers "Create all missing actuals", with a preview.

![The gutter rings next to three expect declarations, and the fix that creates the missing actual in iosMain](images/create-actuals.png)

**Copy as Markdown** copies the filtered list for a coding agent. A line looks like this:

```markdown
- `expect fun nowMillis(): Long` core/platform/src/commonMain/kotlin/tidemark/platform/Clock.kt:3, missing: iosArm64, iosSimulatorArm64
```

## Using it

The tool window is called "Expect/Actual" and starts at the bottom. It is only there in multiplatform projects. Its toolbar has "Refresh Expect Declarations" and "Copy as Markdown". Right-click a row for "Open Expect Declaration" and "Create Missing Actuals". No action has a shortcut.

The options are in Settings, Tools, Toolbelt, Expect and Actual.

| Setting | Default |
|---|---|
| Show coverage in the gutter | On |
| Offer to create all missing actuals on an expect declaration | On |
| Include test source sets | On |

## How it works

[`SourceSetGraph`](src/main/kotlin/nz/adjmunro/toolbelt/expectactual/SourceSetGraph.kt) learns from the last sync which source sets there are and which refine which. That is how one `actual` in `iosMain` counts for both iOS targets.

[`ExpectScanner`](src/main/kotlin/nz/adjmunro/toolbelt/expectactual/ExpectScanner.kt) uses the IDE's word index to parse only the files that contain `expect`. [`Coverage`](src/main/kotlin/nz/adjmunro/toolbelt/expectactual/Coverage.kt) then finds the candidates by name and asks the Kotlin compiler's own matcher which of them fits, so overloads aren't mixed up. All of this happens off the EDT. After an edit, [`ExpectActualModel`](src/main/kotlin/nz/adjmunro/toolbelt/expectactual/ExpectActualModel.kt) checks only the files that the change can affect, and only while the window is open.

[`ActualPlacement`](src/main/kotlin/nz/adjmunro/toolbelt/expectactual/ActualPlacement.kt) decides where stubs go. It picks the fewest source sets that cover what is missing, prefers those that already have actuals, and copies how your other actual files are named.

## Limits

- It needs a Gradle sync to know the targets.
- An `@OptionalExpectation`, and an `expect` with the missing actual error suppressed, count as optional. Room's database constructor is an example.
- If a source set has no folder yet, stubs go to Kotlin's default place for it. The preview shows the path.

[Back to Toolbelt](../README.md)
