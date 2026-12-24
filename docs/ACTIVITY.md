# Activity log

Living record for resuming work. Newest at the bottom. The main session owns this file. Agents report back and don't edit it.

| When | Who | What | State |
|---|---|---|---|
| 2026-11-18 | Adam + Claude | Inventory and feature picks, see `PLUGINS.md` | done |
| 2026-12-24 | main | `git init`, `docs/DESIGN.md` with the open decisions settled | done |
| 2026-12-24 | agent: scaffold | Gradle build, `core`, empty feature modules. Main re-ran the full build: 29 tests pass, verifier compatible | done |
| 2026-12-24 | main | `docs/MODULES.md`, the working rules for feature agents | done |
| 2026-12-24 | agent: blame | Branch `worktree-agent-aeabb8ac3007ffcf2`, 60 tests pass. Tests use fixed sleeps, have the review look | needs review, then merge |
| 2026-12-24 | agent: projectpaths | Branch `worktree-agent-aaf5dcfb019657023`, 49 tests pass | needs review, then merge |
| 2026-12-24 | agent: brackets | Branch `worktree-agent-a10dc6497a6276dbe`, 89 tests pass, images checked by main | needs review, then merge |
| 2026-12-25 | agent: diffbase | Branch `worktree-agent-ad10e4205e824f123` (also carries brackets), 108 tests, images checked by main. Ask for `diff.autoRefreshIndex=false` or `git diff-index` so it never takes the index lock | needs review, then merge |
| 2026-12-24 | agent: review 1 | `brackets` and `projectpaths`, with test-quality. Neither ready: brackets loses colours after a quick undo, projectpaths gives false warnings in five cases. Probes in worktree `agent-a209015a66c265eda` | done |
| 2026-12-25 | agent: brackets | Review findings B1 to B6 and test gaps fixed. Reviewer's probes re-run by main and pass | merged |
| 2026-12-25 | agent: projectpaths | Review findings P1 to P6 and test gaps fixed. Reviewer's probes re-run by main and pass | merged |
| 2026-12-24 | agent: bongo-vet | Vetted: safe, art unlicensed for publishing. Port waits for the scaffold. Clone in the session scratchpad `bongo-src` | vetting done |
| 2026-12-24 | agent: exceptions-dive | `docs/exceptions-deep-dive.md`, design accepted. Fixture probe in scratchpad `probe-gradle` | dive done |
| 2026-12-25 | agent: catalogs | Branch `worktree-agent-aaaaef530e32545be` (also carries brackets), 76 tests pass, images checked by main | needs review, then merge |
| 2026-12-25 | agent: mismatch | Branch `worktree-agent-aa047ba24b1f4f0c3`, 65 tests pass, images checked by main | needs review, then merge |
| 2026-12-25 | main | To fix in blame: `BlameController.kt:199` priority `Int.MIN_VALUE` overflows when negated, use `Int.MIN_VALUE + 1` | open |
| 2026-12-25 | agent: expectactual | Branch `worktree-agent-a3a874dafe5d1f0b9`, 54 tests pass, images checked by main. Squash the two WIP commits | needs review, then merge |
| 2026-12-25 | agent: exceptions-dive | Branch `worktree-exceptions`, 99 tests pass. On real code: OkHttp 43 warnings, AnkiDroid 178, none looked wrong. Decided: ignore `InterruptedException` by default through the visible ignore list, because every `runBlocking` declares it. To do with its review fixes | needs review, then merge |
| 2026-12-25 | agent: review 2 | `diffbase` and `blame`, with test-quality | running |
| 2026-12-25 | agent: review 3 | `catalogs` and `mismatch`, with test-quality. Catalogs: 7 must-fix, mostly what it sends over the network. Mismatch: 3 should-fix. Probes in worktree `agent-a4015e3e819cc0070` | done |
| 2026-12-25 | agent: catalogs | Fixing review findings C1 to C10 and test gaps | running |
| 2026-12-25 | agent: mismatch | Fix review findings M1 to M3 and test gaps | queued |
| 2026-12-25 | agent: bongo-vet | Branch `worktree-bongocat`, 34 tests, images checked by main. Untracked `TmpPerf.kt` in that worktree is left for Adam: a safety check blocked its removal, so nobody should delete it on the agent's behalf. It isn't in the branch | needs review, then merge |
| 2026-12-25 | agent: review 4 | `exceptions`, `expectactual` and `bongocat`, with test-quality. Exceptions: 4 must-fix. Expectactual: 2 must-fix, 5 should-fix. Bongo Cat: 1 optional. Probes in worktree `agent-ae4f8d04559511526` | done |
| 2026-12-25 | agent: exceptions | Fixing review findings E1 to E9, and InterruptedException ignored by default | running |
| 2026-12-25 | agent: expectactual | Fix A1 to A7 and test gaps. Prefer a public way over `KotlinBuildSystemFacade` | queued |
| 2026-12-25 | agent: bongocat | Rethrow cancellation in `BongoCats.guarded`, three stronger tests, then merge | queued |
| 2026-12-25 | main | To fix in `blame`, `catalogs`, `expectactual`: settings are plain `@JvmField val`, which the serialiser skips, so options are lost on restart. Add `@field:OptionTag` and a save-and-load test | open |

## Order of work

1. Scaffold, bongo cat vetting, exceptions deep dive.
2. `brackets`, `blame`, `projectpaths`.
3. `diffbase`, `catalogs`, `mismatch`.
4. `expectactual`, `exceptions`, `bongocat`.
5. Review and test-quality pass per batch, then integration: verifier, sandbox IDE run, README.

Two or three agents at a time. Each edits only its own module. The main session checks the work and commits.
