# Changelog

What changed in each version of Toolbelt. The IDE shows the newest part under "What's New", and it is the text of the release on GitHub.

## 0.2.1 - 2026-12-31

The features are the same as in 0.2.0. This is the first version that arrives as an update.

## 0.2.0 - 2026-12-30

The first public release.

### Editor

- **Rainbow brackets and indent guides**, coloured by depth, with an option to fade everything outside the caret's scope.
- **Type mismatch hints** that show only the part of a Kotlin type that differs.
- **Checked exceptions**: a warning when Kotlin code neither catches nor declares one, with fixes.
- **Zen mode**: press Esc twice to see only your open files, and twice again to leave.
- **Bongo cat**, who taps along as you type.

### Git

- **Git blame** at the end of the caret's line and in the status bar.
- **Diff base**: marks what you changed since the last commit, or since a commit or branch you pick.

### Gradle and Kotlin Multiplatform

- **Version catalogues**: what `libs.x` stands for, newer versions, completion, sorting, and "Why This Version?".
- **Gradle project paths**: completion, checks and links for `project(":x")`.
- **Gradle files**: every build script in one list, labelled with its module.
- **Expect and actual**: a list of missing actuals, with stubs for them.

### Windows and maps

- **Palettes**: separate windows that hold several tool windows, with tabs.
- **Module map**: the Gradle modules and how they depend on each other.
- **Vertical map**: what a function or class connects to, from network and storage up to the UI.

### New since 0.1.0

- Works in IntelliJ IDEA without the Android plugin. Other JetBrains IDEs get the features that don't need Kotlin.
- Zoom buttons and pinch to zoom on both maps.
- Double Esc turns zen mode on as well as off, also with IdeaVim.
