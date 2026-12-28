# Activity log

Living record for resuming work. Newest at the bottom. The main session owns this file. Agents report back and don't edit it.

| When | Who | What | State |
|---|---|---|---|
| 2026-11-18 | Adam + Claude | Inventory of third-party plugins and feature picks | done |
| 2026-12-24 | main | `git init`, `docs/DESIGN.md` with the open decisions settled | done |
| 2026-12-24 | agent: scaffold | Gradle build, `core`, empty feature modules. Main re-ran the full build: 29 tests pass, verifier compatible | done |
| 2026-12-24 | main | `docs/MODULES.md`, the working rules for feature agents | done |
| 2026-12-24 | agent: blame | Branch `worktree-agent-aeabb8ac3007ffcf2`, 60 tests pass. Tests use fixed sleeps, have the review look | merged |
| 2026-12-24 | agent: projectpaths | Branch `worktree-agent-aaf5dcfb019657023`, 49 tests pass | merged |
| 2026-12-24 | agent: brackets | Branch `worktree-agent-a10dc6497a6276dbe`, 89 tests pass, images checked by main | merged |
| 2026-12-25 | agent: diffbase | Branch `worktree-agent-ad10e4205e824f123` (also carries brackets), 108 tests, images checked by main. Ask for `diff.autoRefreshIndex=false` or `git diff-index` so it never takes the index lock | merged |
| 2026-12-24 | agent: review 1 | `brackets` and `projectpaths`, with test-quality. Neither ready: brackets loses colours after a quick undo, projectpaths gives false warnings in five cases. Probes in worktree `agent-a209015a66c265eda` | done |
| 2026-12-25 | agent: brackets | Review findings B1 to B6 and test gaps fixed. Reviewer's probes re-run by main and pass | merged |
| 2026-12-25 | agent: projectpaths | Review findings P1 to P6 and test gaps fixed. Reviewer's probes re-run by main and pass | merged |
| 2026-12-24 | agent: bongo-vet | Vetted: safe, art unlicensed for publishing. Port waits for the scaffold. Clone in the session scratchpad `bongo-src` | vetting done |
| 2026-12-24 | agent: exceptions-dive | `docs/exceptions-deep-dive.md`, design accepted. Fixture probe in scratchpad `probe-gradle` | dive done |
| 2026-12-25 | agent: catalogs | Branch `worktree-agent-aaaaef530e32545be` (also carries brackets), 76 tests pass, images checked by main | merged |
| 2026-12-25 | agent: mismatch | Branch `worktree-agent-aa047ba24b1f4f0c3`, 65 tests pass, images checked by main | merged |
| 2026-12-25 | main | To fix in blame: `BlameController.kt:199` priority `Int.MIN_VALUE` overflows when negated, use `Int.MIN_VALUE + 1` | done |
| 2026-12-25 | agent: expectactual | Branch `worktree-agent-a3a874dafe5d1f0b9`, 54 tests pass, images checked by main. Squash the two WIP commits | merged |
| 2026-12-25 | agent: exceptions-dive | Branch `worktree-exceptions`, 99 tests pass. On real code: OkHttp 43 warnings, AnkiDroid 178, none looked wrong. Decided: ignore `InterruptedException` by default through the visible ignore list, because every `runBlocking` declares it. To do with its review fixes | merged |
| 2026-12-25 | agent: review 2 | `diffbase` and `blame`, with test-quality. Diffbase: 3 must-fix, 6 should-fix. Blame: 2 must-fix, 2 should-fix. Probes and trial fixes (`6b417c7`) in worktree `agent-a1535f8320a44b9c7` | done |
| 2026-12-25 | main | Found why tests hang now and then: Android Studio's Gemini plugin copies skills into `~/.android-studio/skills` at every start, and the new files interrupt a running highlight. Gemini is now off in the test and sandbox IDEs. Its past runs added eight skill folders there, the same ones Adam's own IDE installs, so they stay | done |
| 2026-12-25 | agent: diffbase | Review findings D1 to D9 and test gaps fixed. 141 tests, plus the reviewer's 20 re-run by main: one fails on purpose, because the write-ahead-log check is one level up | merged |
| 2026-12-25 | main | All nine modules merged. `check buildPlugin verifyPlugin` passes: 875 tests, verifier Compatible | done |
| 2026-12-25 | main | Sandbox run with a small Gradle project and a small multiplatform one, both synced. It found one bug: `exceptions` failed in any file that calls a function such as `listOf` when a library has its sources attached. Fixed, with a test that failed before. The runs after that logged no errors | done |
| 2026-12-25 | agent: blame | Review findings B1 to B4 and test gaps fixed. 70 tests, plus the reviewer's 9 re-run by main | merged |
| 2026-12-25 | main | `README.md` written and checked against all nine modules | done |
| 2026-12-25 | agent: review 3 | `catalogs` and `mismatch`, with test-quality. Catalogs: 7 must-fix, mostly what it sends over the network. Mismatch: 3 should-fix. Probes in worktree `agent-a4015e3e819cc0070` | done |
| 2026-12-25 | agent: catalogs | Review findings C1 to C10 and test gaps fixed, 149 tests. Main read the network code and re-ran the reviewer's probes: three still fail, and all three assert things the new rules changed on purpose | merged |
| 2026-12-25 | agent: mismatch | Review findings M1 to M3 and test gaps fixed. 82 tests, plus the reviewer's 19 re-run by main | merged |
| 2026-12-25 | agent: bongo-vet | Branch `worktree-bongocat`, 34 tests, images checked by main. | merged |
| 2026-12-25 | agent: review 4 | `exceptions`, `expectactual` and `bongocat`, with test-quality. Exceptions: 4 must-fix. Expectactual: 2 must-fix, 5 should-fix. Bongo Cat: 1 optional. Probes in worktree `agent-ae4f8d04559511526` | done |
| 2026-12-25 | agent: exceptions | Review findings E1 to E9 fixed, and InterruptedException ignored by default. 129 tests, plus the reviewer's 16 re-run by main. AnkiDroid went from 178 warnings to 170, all InterruptedException | merged |
| 2026-12-25 | agent: expectactual | Review findings A1 to A7 and test gaps fixed, internal API gone. 77 tests, plus the reviewer's 9 re-run by main | merged |
| 2026-12-25 | main | Bongo Cat: cancellation rethrown, four tests added, each checked against a planted fault. 38 tests | merged |
| 2026-12-25 | main | To fix in `blame`, `catalogs`, `expectactual`: settings are plain `@JvmField val`, which the serialiser skips, so options are lost on restart. Add `@field:OptionTag` and a save-and-load test | done |
| 2026-12-25 | main | Adam asked for a zen mode and a combined tool window panel. Checked that the platform allows both, wrote the design, added empty `zen` and `panel` modules | done |
| 2026-12-26 | agent: zen | Branch `worktree-agent-a9c2868d9bc58d3b5`. Review findings fixed, except that a project closed in zen mode keeps its tool windows hidden if the plugin goes, which the README says. 77 tests, plus the reviewer's 14 re-run by main | merged |
| 2026-12-26 | agent: review 5 | `zen`, with test-quality. 4 must-fix, 6 should-fix: settings changed in zen mode lost on restart, and Esc counted when it had closed something. Probes on `worktree-agent-a790d8ea1ee7509fb` | done, fixes running |
| 2026-12-25 | agent: palette | First built as one window with six fixed slots (`panel`, `83df8a6`). Adam then asked for several, snapped by mouse, so it was rebuilt as `palette` with a free split tree. Branch `worktree-agent-af01cbecca2652672` at `fd3622b`, 91 tests, seen working off screen, pictures checked by main | in review |
| 2026-12-25 | agent: review 6 | `palette`, with test-quality. 5 must-fix, 8 should-fix. No tool window was lost, but button order and docking previews were wrong. Probes on `worktree-agent-ab6d5be19bf6f9520` | done |
| 2026-12-25 | agent: palette | All findings fixed, then two more from a second check. `49d0b2a`, 129 tests. Main re-ran the reviewer's 34 probes: one fails, because it asserts something the IDE needs. Docking preview now matches the result, pictures checked by main | merged |
| 2026-12-25 | main | Adam chose double Esc over caps lock for zen mode, and asked for visual checks that don't take over his screen. `tools/offscreen/run.sh` does that: the IDE ran with no window on screen and his browser stayed in front | done |
| 2026-12-25 | main | Fixed in `diffbase`: on unload, clearing the editors asked for settings that were already gone, which logged an error. Found by the panel agent. The new test failed before the fix. 142 tests | done |
| 2026-12-25 | main | Fixed in `brackets`: the same unload error as in `diffbase`, from its caret and scroll listeners. Found by the zen agent. The new test failed before the fix | done |
| 2026-12-25 | main | Adam wants the repo under his personal account and the name `nz.adjmunro.toolbelt`. All commits already use the personal identity. To do once `zen` and `palette` are merged: `dev.toolbelt` becomes `nz.adjmunro.toolbelt` everywhere, and the plugin ID becomes `nz.adjmunro.toolbelt`. Settings files keep their names. The plugin isn't installed yet, so nothing has to migrate | done |
| 2026-12-25 | main | Adam prefers copyleft: GPL-3.0-or-later with a permission for the IDEs, credits in `NOTICE.md`. Compared all our code with every source that was read: nothing copied. To do last, once every branch is merged: take the plugin inventory out of the history | done |
| 2026-12-25 | main | Adam made the private repo `adjmunro/toolbelt`, now `origin`. Empty, and reached as his personal account. Pushed on 2026-12-26, `main` only, after the rename and the history clean-up | done |
| 2026-12-26 | main | Adam asked to keep the feature list. `docs/FEATURES.md` has it, with the numbers from November and what is left for later | done |
| 2026-12-26 | agent: review 5 | Checked the zen mode fixes. One left: an Esc that dismissed a grey suggestion still counted. Fixed by main, with a test that failed before | done |
| 2026-12-26 | main | Zen mode and palettes together, off screen: in, double Esc twice, out, a restart with both on, and closing the palette. All as expected, nothing logged | done |
| 2026-12-26 | main | One `diffbase` test failed whenever Gradle had been started by `tools/offscreen/run.sh`: a script's background jobs ignore the signal the IDE stops Git with. The runner puts it back now | done |
| 2026-12-26 | main | Final run under the new name: 1,084 tests pass, verifier Compatible, zip built | done |
| 2026-12-26 | main | Adam picked the Gradle files view next. Design written. Finding the modules moves out of `projectpaths` into a shared `gradlemodel` | done |
| 2026-12-26 | agent: gradlefiles | `gradlemodel` moved out of `projectpaths` and given one entry point. `gradlefiles` built, then two rounds of review findings fixed. Tests: 17, 79 and 58. Main re-ran the reviewer's probes: two fail, and the reviewer agrees that both ask for the wrong thing | merged |
| 2026-12-26 | agent: review 7 | `gradlefiles` and `gradlemodel`, with test-quality. 4 must-fix, 4 should-fix, mostly wrong or doubled entries: after a failed sync, through a symlink, with both a Groovy and a Kotlin script, and for renamed modules. Fast and clean with 500 modules. A second look found five more, one of them a new doubled entry. Probes on `worktree-agent-a1fb1d79d2a0c9217` | done |
| 2026-12-26 | agent: readmes | A README with pictures for each module, linked from the main one. Taking the pictures found that "Why This Version?" never worked in a real IDE | merged |
| 2026-12-26 | main | Fixed "Why This Version?": the IDE refuses a light service whose class is open. `ServicesTest` now checks every module for that. Also the mismatch tooltip's frame and place, the width of the Module column, and the wrong text under "Allow network access" | done |
| 2026-12-26 | main | Final run with the Gradle files view: 1,163 tests pass, verifier Compatible, zip built, seen off screen on its own and in a palette with nothing logged | done |
| 2026-12-26 | main | Pushed up to `3b98a94`, on Adam's word. He said to move on, so the module map is next. Design written | done |
| 2026-12-26 | agent: modulemap | `gradlemodel` learns dependencies between modules, and the new `modulemap` module draws them. Then two rounds of review findings fixed. Tests: 68 and 60. Branch `worktree-agent-acfbdff6e78ee5cac` | merged |
| 2026-12-26 | agent: review 8 | `modulemap` and `gradlemodel`, with test-quality. First look: 1 must-fix, 6 should-fix, mostly accessors that gave no arrow and removed dependencies that came back. 15 of 16 planted faults got past the tests. Second look: two of the fixes were at fault, one of them drawing arrows that don't exist. Probes on `review-modulemap`, `-2` and `-3` | done |
| 2026-12-26 | main | Took out the rule that guessed which synced dependencies are direct, as it drew arrows that don't exist. What a plugin adds has no arrow if the module can get to it another way. Re-ran the reviewer's probes on the final code: two fail, both for something left out on purpose | done |
| 2026-12-26 | main | Final run with the module map: 1,277 tests pass, verifier Compatible, zip built. Seen off screen on a made-up project: before and after a sync, one click, a double click and test dependencies, next to the Gradle files view, with nothing logged | done |
| 2026-12-26 | main | Pushed up to `17938ca`, on Adam's word. Then the vertical map: a design in `docs/DESIGN.md` for him to read before any code, and what it rests on in `docs/vertical-map-study.md` | waiting for Adam |
| 2026-12-26 | agents: two studies | One traced 19 starts through Now in Android, kotlinconf-app and AnkiDroid with a script and by hand. The other looked at what Android Studio can answer. Read only, nothing run in an IDE. Now in Android and kotlinconf-app were read from the web, not cloned | done |
| 2026-12-26 | agent: review 9 | The vertical map design, with test-quality. First look: 7 must-fix, mostly rules that weren't the ones tested. Second look: 6 more, most of them from the rewrite. All taken into the design | done |
| 2026-12-27 | main | Adam named the libraries for the vertical map. Its rules now cover shared ViewModels, state in base classes, decorators, and Hilt with Koin, and repositories close when a map gets too big. Tried on paper only. The exact rules moved to the study | waiting for Adam |
| 2026-12-27 | main | Adam said to start step 1 of the vertical map, then to go on with everything on the list. After the map: 4.3, 5.1, 5.2 and 5.4, planned in `docs/DESIGN.md` | done |
| 2026-12-27 | agent: hand lists | What belongs on six maps, listed by hand, and a made-up multiplatform sample. In the scratchpad, `vertical/expected` and `vertical/sample`. It found four gaps in the rules | done |
| 2026-12-27 | agent: timing | Now in Android, AnkiDroid and the sample in the off-screen IDE, and how long its searches take. Branch `worktree-agent-ad348f93b1143fe91`, results in `vertical/env/results.md`. Ten searches in a row in AnkiDroid: 0.4 s, and 2.7 s right after adding a function. No commits | done |
| 2026-12-27 | agent: search | `verticalmap`, the search only. Branch `worktree-agent-aba46f2eebd95995c`. First run on real projects: under 3 s for each map, 16 of 90 boxes missing and 1 wrong. After fixing the causes 0 and 1, and on six maps it hadn't seen 3 and 7 of 54 | step 1 passed |
| 2026-12-27 | main | The off-screen IDE rewrote `.knownPackages`, 16 bytes, in Adam's Android SDK. It has a copy of the SDK now. Told Adam | done |
| 2026-12-27 | agent: catalogues | 4.3, 5.1, 5.2 and 5.4. Branch `worktree-agent-afe953e349f79fdc8`. Two rounds of review findings fixed, 213 tests | merged |
| 2026-12-27 | agent: review 10 | The catalogue additions, with test-quality. Probes on `review-catalogs-later`. 4 must-fix, all in the fixes for scripts. A second look found 5 more points | done |
| 2026-12-27 | agent: hand lists | Six more, which the search's builder doesn't see, in `vertical/holdout`. They decide whether the map gets built. Draw and compare with `vertical/unseen.sh <name>` | done |
| 2026-12-27 | main | Usage limit at about 12:40, reset at 15:10. All three agents resumed | done |
| 2026-12-27 | agent: review 11 | The vertical map's search, with test-quality. Findings in `vertical/review-search.md`, probes on `review-vertical-search`. 3 must-fix, all wrong maps in ordinary code. 10 of 24 planted faults got past the tests. All worked on. A second look on `review-vertical-search-2` found one more, a list's `single { }` taken for a Koin definition | done |
| 2026-12-27 | agent: vertical map | The picture, getting around, and closing boxes, on top of the search's branch. Shares a new module `canvas` with the module map. Branch `worktree-agent-a59c4b1b01b868d34`, search joined up to `38db431`. 60, 225 and 2 tests | merged |
| 2026-12-27 | agent: review 12 | The vertical map's drawing and `canvas`, with test-quality. Findings in `vertical/review-drawing.md`, probes on `review-vertical-drawing`. 18 points, all fixed | done |
| 2026-12-27 | main | Usage limit at about 16:40, reset at 20:10. The hidden maps on the joined version: 2 missing and 7 wrong of 54. The six wrong ones that are crash reports and statistics show because the test copy of AnkiDroid lacks ACRA | done |
| 2026-12-27 | main | Moved to a new conversation at about 21:45, which joined the search and the drawing on `vertical-map-final` | done |
| 2026-12-27 | agent: review 13 | The joined vertical map, without test-quality, which Adam paused to save usage. Probes on `review-vertical-final`. 1 must-fix: the fix for `single { }` made real Koin definitions of a library's type count as uses. 3 smaller ones. All fixed on `vertical-map-fixes`. A second look, with 400 random maps, found one more small one, fixed too | done |
| 2026-12-27 | agent: a look off screen | The vertical map on AnkiDroid, Now in Android and the sample, in light and dark. Found that the keyboard's menu lost the selection on a map zoomed far out. Fixed and seen again. No log entry has a stack with the plugin in it. New pictures for the README | done |
| 2026-12-28 | main | Merged the vertical map. Final run on `main`: 1,635 tests pass, verifier Compatible, zip built. The 14 maps drawn once more: of 144 boxes 2 are missing and 3 wrong. Everything on the list is done. Pushed later that day, on Adam's word | done |
| 2026-12-28 | agent: map zoom | Adam found that a huge Vertical Map, fitted in, couldn't be zoomed back into: there were no zoom buttons, and pinches never reached either map. Fixed both, with buttons and ⌘+ and ⌘-. A review with 3,000 random maps found five small points, all fixed. Tried off screen on a map of 53 boxes. Branches `map-zoom` and `map-zoom-fixes` | merged |
| 2026-12-28 | agent: double Esc | Adam pressed double Esc to turn zen mode on, and it only worked inside it. He decided that it is a full switch, both ways. A review and a try off screen found that it couldn't leave with all files closed, and that IdeaVim, which he uses, takes every Esc. Both fixed, and tried with IdeaVim 2.50.0, which he allowed to be downloaded for it. Also fixed: a late write could bring zen mode back at the next start. Branches `zen-enter`, `zen-enter-fixes` and `zen-vim` | merged |
| 2026-12-28 | main | Merged both. Final run on `main`: 1,703 tests pass, verifier Compatible, zip built. The joined build tried off screen: the zoom buttons on the big map, and double Esc in 82 cases with IdeaVim | done |

The reviewers' probes are on branches named after the worktrees above. They were never meant to be merged.

## Still to check by hand

Tests and the scripted sandbox runs can't press keys or click, so nobody has seen these in a real IDE yet.

- **Blame:** holding ⌥, clicking the status bar text, and the update after a commit in a terminal.
- **Diff base:** the switcher popup, the Git log menu, and the Android project view.
- **Version catalogues:** choosing a newer version from the gutter icon, and "Why This Version?".
- **Gradle project paths:** Groovy scripts and composite builds after a sync.
- **Expect and actual:** the tool window on a real project. With Room, the database constructor should say "optional" before the first build.
- **Checked exceptions:** how much it warns about in your own apps.
- **Bongo cat:** all of it, with your own keyboard layout or input method.
- **Zen mode:** whether double Esc feels right on a real keyboard, with your own `.ideavimrc`, and whether it ever switches when you didn't mean it, full screen, the title bar, and Run staying hidden when you start an app.
- **Palettes:** everything with a real mouse. The tabs next to the red, yellow and green buttons, dragging by the strip, snapping a window the IDE floats by its own title bar, more than one screen, and any window tiling tool.
- **Gradle files:** the icon at its real size, the right-click menu, and whether following the editor feels right.
- **Both maps:** pinching on a real trackpad, in the main window and in a palette. It never worked before 2026-12-28.
- **Module map:** scrolling and ⌘ scroll on a real trackpad, in the main window and in a palette. Whether the speeds feel right, the icon at its real size, the tooltips, and VoiceOver reading the boxes. And your own projects: does each dashed arrow have a reason?
- **Vertical map:** your own apps first of all: is anything missing, or there for no reason? Then the same as for the module map: the trackpad, the icon, the tooltips and VoiceOver. The context menu from the keyboard, and whether the faded boxes of a selected path are still readable in the dark theme.
- **The plugin:** installing and removing it without a restart.

## Order of work

1. Scaffold, bongo cat vetting, exceptions deep dive.
2. `brackets`, `blame`, `projectpaths`.
3. `diffbase`, `catalogs`, `mismatch`.
4. `expectactual`, `exceptions`, `bongocat`.
5. Review and test-quality pass per batch, then integration: verifier, sandbox IDE run, README.

Two or three agents at a time. Each edits only its own module. The main session checks the work and commits.
