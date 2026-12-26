# Working on a module

Read [DESIGN.md](DESIGN.md) for what each feature does. This page is how to build one.

## Ground rules

- Edit only your own module's folder. If `core` or the build needs a change, make the smallest one that works, in its own commit, and say so in your report.
- Work in your own git worktree. Two Gradle builds in one checkout corrupt each other.
- Commit to your worktree's branch. Never push, never touch `main`, never switch branches in another checkout.
- Don't start, stop or configure the installed Android Studio, and don't write to `~/Library`, `~/.android` or `~/.gradle` config.
- Never run plain `runIde`. It takes over Adam's screen and focus. Visual checks run off screen, see "Seeing it work".
- The plugin verifier shares `~/.pluginVerifier` between worktrees and fails if two run at once. Set `JAVA_TOOL_OPTIONS=-Dplugin.verifier.home.dir=<folder under your build directory>` when you run it.
- Never run `./gradlew --stop`. It kills other agents' daemons.
- `git clone` from GitHub over HTTPS gets rewritten to SSH and fails. Use `GIT_CONFIG_GLOBAL=/dev/null git clone …` for public repos, into the scratchpad.
- Build 262 is newer than most documentation. Check an API with `javap` against the jars in `~/Applications/Android Studio.app/Contents` before relying on it.

## Snippets

Each module already has a `<feature>` entry, a `Feature` object, and its bundled plugins.

Toggle:

```kotlin
if (!BlameFeature.isEnabled) return // any thread, don't cache it
BlameFeature.onToggle(parentDisposable) { enabled -> }
```

Child settings page, in `toolbelt-<module>.xml`:

```xml
<extensions defaultExtensionNs="com.intellij">
  <applicationConfigurable parentId="nz.adjmunro.toolbelt.settings" id="nz.adjmunro.toolbelt.settings.blame"
      displayName="Git Blame" instance="nz.adjmunro.toolbelt.blame.BlameConfigurable"/>
</extensions>
```

Another bundled plugin needs `bundledPlugins("Git4Idea")` in the module's `build.gradle.kts` and `<depends>Git4Idea</depends>` in its XML.

A module that calls `gradleBuilds` puts `gradlemodel` in its test IDE too, as `gradlefiles/build.gradle.kts` does.

Tests that need types use `JvmProjectDescriptor` from `core`, and `runInDispatchThread() = false` because the Analysis API refuses the EDT. `mismatch/src/test/kotlin/nz/adjmunro/toolbelt/mismatch/AnalysisApiTest.kt` is a working example.

## Seeing it work

`tools/offscreen/run.sh` starts the sandbox IDE with no window, no Dock icon and no focus change. It patches the IDE's Java so macOS is never asked to show a window. Swing still believes the windows are open, so layout, painting and focus inside the IDE behave as usual.

```zsh
tools/offscreen/run.sh <project folder> <file to open> <seconds> -Dtestscript.filename=<IDE script>
```

- The project must be a throwaway one, never one of Adam's.
- Don't pass a `build.gradle.kts` or `settings.gradle.kts` as the file to open. The IDE takes it for a project and stops at a question.
- Take pictures with `%takeScreenshot` in an IDE script, or `Component.paint` from a driver plugin that you don't commit.
- Post Java mouse and key events into the event queue. Never create input at the macOS level.
- It can't show anything macOS draws itself: title bars, the menu bar, native window drags, full screen. Leave those for Adam and say so.
- One run at a time in each checkout.
- It has its own copy of the Android SDK in `build/offscreen/sdk`, and points the project's `local.properties` there. Studio writes to the SDK it finds, and Adam's isn't ours to change.
- An Android project needs `org.gradle.tooling.parallel=true` in its `gradle.properties`, or Studio stops at a question about it.

## Tests

- Test behaviour a user would notice, through the real extension point where you can. A test should fail if the feature breaks and survive a refactor.
- For each bug you find while building, add the test that would have caught it.
- Don't assert on mocks of the platform. Don't weaken or skip a test to get a pass.
- Test the feature switched off, and switched off and on again.
- Tests use one flat classpath and the real IDE doesn't, so a green test doesn't prove a class loads. Run `./gradlew verifyPlugin` before you finish.

## Done

`./gradlew :<module>:check` and `./gradlew buildPlugin verifyPlugin` pass in your worktree, with no "internal API" or "deprecated API" finding from the verifier that you can't justify in a comment. Work is committed. The report lists what you built against each feature number, what you left out, what you're unsure of, and what only a person looking at the IDE can confirm.

Code comments and docs: short, plain, British spelling, no em dashes. Comment the reason, not the mechanics.
