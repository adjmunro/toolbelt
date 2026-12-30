# Working on Toolbelt

[docs/DESIGN.md](docs/DESIGN.md) says what each feature does and why. This page is about building, testing and releasing them.

## Build it

You need macOS or Linux, JDK 25 and Android Studio 2026.2.3. The build compiles and tests against that copy, because it is the exact IDE the plugin runs in. It looks in `Applications` and `~/Applications` on macOS, and in `~/android-studio`, `/opt` and `/usr/local` on Linux.

```zsh
./gradlew buildPlugin
```

The zip ends up in `build/distributions`. If Android Studio is somewhere else, add `-Ptoolbelt.androidStudio="/path/to/it"`.

To run every check, which takes a few minutes:

```zsh
./gradlew check buildPlugin verifyPlugin
```

Never run two Gradle builds in one checkout at once. They overwrite each other's build folders. Use a second Git worktree.

## Try it

`./gradlew runIde` starts an IDE with its own settings, in `.intellijPlatform/sandbox`. There is one exception. If Google's question about usage statistics comes up, the answer goes into your own `~/.android`.

On a Mac, `tools/offscreen/run.sh` does the same with no window, no Dock icon and no change of focus. It patches the IDE's Java so that macOS is never asked to show a window. Swing still believes the windows are open, so layout, painting and focus inside the IDE behave as usual.

```zsh
tools/offscreen/run.sh <project folder> <file to open> <seconds> -Dtestscript.filename=<IDE script>
```

- Use a throwaway project. The script changes its `local.properties`.
- Don't pass a `build.gradle.kts` or `settings.gradle.kts` as the file to open. The IDE takes it for a project and stops at a question.
- Take pictures with `%takeScreenshot` in an IDE script, or with `Component.paint` from a driver plugin.
- Post Java mouse and key events into the event queue, not into macOS.
- It can't show what macOS draws: title bars, the menu bar, window drags and full screen.
- An Android project needs `org.gradle.tooling.parallel=true` in its `gradle.properties`, or Studio stops at a question about it.

## Modules

Each feature is a module that depends only on [`core`](core/README.md), on [`gradlemodel`](gradlemodel/README.md) if it needs to know the Gradle modules, and on [`canvas`](canvas/README.md) if it draws a map.

To remove one, delete its folder and its lines in `settings.gradle.kts` and `build.gradle.kts`. Its `xi:include` is in `src/main/resources/META-INF`, in the file that says when it loads:

| File | Loads |
|---|---|
| `plugin.xml` | In every IDE |
| `with-git.xml` | With the Git plugin |
| `with-kotlin.xml` | With Kotlin, Java, Gradle, Groovy and TOML. Switch one of those off and all of these features go |
| `with-android.xml` | With the Android plugin |

A class that uses another plugin's code may only be named in the file that needs that plugin.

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

## Tests

- Test behaviour a user would notice, through the real extension point where you can. A test should fail if the feature breaks and survive a refactor.
- For each bug you find while building, add the test that would have caught it.
- Don't assert on mocks of the platform. Don't weaken or skip a test to get a pass.
- Test the feature switched off, and switched off and on again.
- Tests use one flat classpath and the real IDE doesn't, so a green test doesn't prove a class loads. Run `./gradlew verifyPlugin` before you finish.

## Before you open a pull request

`./gradlew check verifyPlugin` passes, with no new finding about internal or deprecated API unless a comment says why there is no other way.

Code comments and docs are short and plain, in British spelling, without em dashes. Comment the reason, not the mechanics. Build 262 is newer than most documentation, so check an API with `javap` against the jars in Android Studio before you rely on it.

## Release a version

1. Add a `## <version> - <date>` section to the top of [CHANGELOG.md](CHANGELOG.md). It becomes the "What's New" text in the IDE and the text of the release.
2. Put the same number in `gradle.properties`. IDEs only offer a higher number as an update.
3. Commit, push to `main`, and wait for [the build](https://github.com/adjmunro/toolbelt/actions/workflows/build.yml) to pass.
4. Tag that commit and push the tag:

   ```zsh
   git tag v0.2.1
   git push origin v0.2.1
   ```

[release.yml](.github/workflows/release.yml) makes the release from the zip and the `updatePlugins.xml` that the build on `main` made of that commit, so what people get is what was tested. IDEs update from that `updatePlugins.xml`. It stops if:

- the tag, `gradle.properties` and the changelog don't agree
- the commit isn't on `main`, or its tests haven't passed there
- the same or a higher version is out

Nothing else publishes: a push to `main` only runs the tests. `./gradlew releaseFiles` makes the same files in `build/release`.

If it stops before the release is out, fix that and move the tag: `git tag -f v0.2.1`, then `git push -f origin v0.2.1`. Once a version is out, leave its tag alone and use a new number.

[build.yml](.github/workflows/build.yml) runs on every push to `main` and every pull request. It also starts five other IDEs with the plugin and counts the features. When one of those fails, change the table in the README or fix the plugin.

For a new Android Studio, change the address and checksum in `tools/ci/install-studio.sh`, and the version here.
