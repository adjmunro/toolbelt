# Activity log

Living record for resuming work. Newest at the bottom. The main session owns this file. Agents report back and don't edit it.

| When | Who | What | State |
|---|---|---|---|
| 2026-11-18 | Adam + Claude | Inventory and feature picks, see `PLUGINS.md` | done |
| 2026-12-24 | main | `git init`, `docs/DESIGN.md` with the open decisions settled | done |
| 2026-12-24 | agent: scaffold | Gradle build, `core`, empty feature modules | running |
| 2026-12-24 | agent: bongo-vet | Vet Typing Bongo Cat, then port it | running |
| 2026-12-24 | agent: exceptions-dive | How Csense works, false positives, K2 design | running |

## Order of work

1. Scaffold, bongo cat vetting, exceptions deep dive.
2. `brackets`, `blame`, `projectpaths`.
3. `diffbase`, `catalogs`, `mismatch`.
4. `expectactual`, `exceptions`, `bongocat`.
5. Review and test-quality pass per batch, then integration: verifier, sandbox IDE run, README.

Two or three agents at a time. Each edits only its own module. The main session checks the work and commits.
