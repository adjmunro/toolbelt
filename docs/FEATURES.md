# Feature list

What I asked for, what was left out, and what may come later. Numbers 1 to 10 are from the list agreed on 2026-11-18 and 19, and the design uses them too. [DESIGN.md](DESIGN.md) says how each one should behave, and [NOTICE.md](../NOTICE.md) credits the plugins that had the ideas first.

**Done** is in Toolbelt. **Later** is wanted, but not now. **No** was turned down or isn't needed.

## 1. Brackets and indent guides

| | Feature | |
|---|---|---|
| 1.1 | Colour `()` `[]` `{}` by nesting depth | Done |
| 1.2 | Colour `<>` generics too, using the syntax tree so that "less than" is never coloured | Done |
| 1.3 | Rainbow indent guides, and a stronger one for the caret's scope | Done |
| 1.4 | Highlight the scope around the caret | Done |
| 1.5 | Fade the brackets outside that scope, with adjustable strength | Done |
| 1.6 | Kotlin, `.kts`, Groovy, Java, XML, HTML, JSON, TOML and YAML | Done |

## 2. Git blame

| | Feature | |
|---|---|---|
| 2.1 | Blame at the end of the caret's line only | Done |
| 2.2 | Blame on every line | No |
| 2.3 | Popup with the full commit details | No |
| 2.4 | Blame in the status bar, as an entry of its own | Done |
| 2.5 | Author, date and time, and the first line of the message. ⌥ swaps relative and exact dates | Done |
| | Right-click, "Copy Commit Ref" | Done |

## 3. Diff base

Discussed separately on 2026-11-19. The open questions were settled in the design.

| | Feature | |
|---|---|---|
| 3.1 | Base: uncommitted changes | Done |
| 3.2 | Base: a commit | Done |
| 3.3 | Base: a branch, from where mine forked | Done |
| 3.4 | Base: a branch, compared directly, for parallel branches | Done |
| 3.5 | Base: the parent branch in a stack, found automatically | Done |
| 3.6 | Local and remote branches, without fetching | Done |
| 3.7 | Uncommitted and unsaved edits always count | Done |
| 3.8 | Colours in the project tree | Done |
| 3.9 | Deleted files as ghost entries in the tree | Done |
| 3.10 | The IDE's own gutter markers stay as they are | Done |
| 3.11 | Green and red line backgrounds | Done |
| 3.12 | Changed words highlighted inside a line | Done |
| 3.13 | Deleted lines shown in place | Done |
| 3.14 | Marks on the scrollbar | Done |
| 3.15 | Status bar entry that switches the base | Done |
| 3.16 | The base is remembered for each branch | Done |
| 3.17 | An action to turn it on and off, which can have a shortcut | Done |
| 3.18 | Pick a base from the Git log | Done |

## 4. Version catalogues, in the TOML

| | Feature | |
|---|---|---|
| 4.1 | ⌘-click a library to open Maven Central or MvnRepository | Done |
| 4.2 | Release notes and one-click version change from the `[versions]` gutter | Done |
| 4.3 | Sort the groups. If this is ever built, it should understand sections and sort inside them | Later |
| 4.4 | Show the resolved version when it differs, with "Why This Version?" | Done |
| 4.5 | Copy the dependency declaration, somewhere easy to notice | Done |

## 5. Version catalogues, everywhere else

| | Feature | |
|---|---|---|
| | In build scripts, show the coordinates and version that `libs.x` stands for | Done |
| 5.1 | Jump between the TOML and the build scripts. The IDE seems to do this already, which is still to be confirmed | Later |
| 5.2 | Unused entries. The IDE already flags those with no references. More useful would be the Dependency Analysis Gradle Plugin's findings for each module, unused and misdeclared, shown in the IDE | Later |
| 5.3 | Autocomplete in the TOML | Done |
| 5.4 | Other catalogue names and locations. Any `*.versions.toml` works, and the hints in build scripts follow the synced project's names. "Copy Dependency Declaration" still takes the name from the file | Later |

## 6. Gradle project paths

| | Feature | |
|---|---|---|
| 6.1 | Autocomplete in `project(":…")` | Done |
| 6.2 | Flag unknown paths | Done |
| 6.3 | ⌘-click and gutter icon to the module's build file | Done |

## 7. Expect and actual

| | Feature | |
|---|---|---|
| 7.1 | A list of every `expect` and which targets have an `actual` | Done |
| 7.2 | Flag a missing `actual`, and write the stub | Done |
| 7.3 | Gutter icons for coverage | Done |
| 7.4 | HTML and CSV export | No |
| | Instead of 7.4: copy or export the filtered list as Markdown, for a coding agent | Done |

## 8. Checked exceptions

The most useful plugin of the lot, but with false positives. See the [deep dive](exceptions-deep-dive.md).

| | Feature | |
|---|---|---|
| 8.1 | Warn when a call can throw and nothing handles it | Done |
| 8.2 | Fixes: wrap in `try`/`catch`, or add `@Throws` | Done |
| 8.3 | Follow exceptions through lambdas | Done |
| 8.4 | A list of exceptions to ignore | Done |

## 9. Type mismatch hints

| | Feature | |
|---|---|---|
| 9.1 | Show only the part of a type that differs, and improve on the original | Done |

## 10. Bongo cat

| | Feature | |
|---|---|---|
| 10.1 | Keep the cat. Write the code ourselves, since the original listens to every key | Done |

## 11. Zen mode

Asked for on 2026-12-25.

| | Feature | |
|---|---|---|
| 11.1 | Only the open files, splits included, and a narrow border | Done |
| 11.2 | Double Esc shows and hides the tool windows. No hover zones | Done |

## 12. Palettes

Asked for on 2026-12-25.

| | Feature | |
|---|---|---|
| 12.1 | Separate windows that each hold several tool windows and no code | Done |
| 12.2 | Tabs for different sets of tool windows | Done |
| 12.3 | More than one palette | Done |
| 12.4 | Join floating windows and split them apart with the mouse | Done |

## 13. Gradle files

Asked for on 2026-12-25.

| | Feature | |
|---|---|---|
| 13.1 | A list of only the Gradle files and `libs.versions.toml` | Done |
| 13.2 | Each build script labelled with its module, and the root one with the project's name | Done |

## 14. Module map

Asked for on 2026-12-25.

| | Feature | |
|---|---|---|
| 14.1 | A map of the Gradle modules, with an arrow for each dependency | Done |
| 14.2 | Click a module to open its build file | Done |
| 14.3 | Dashed arrows for what only a sync knows, and dotted ones for tests | Done |
| 14.4 | Show only what is connected to a module, near or far | Done |

## 15. Vertical map

Asked for on 2026-12-25. There is a [design](DESIGN.md#vertical-map) to read, and nothing is built.

| | Feature | |
|---|---|---|
| 15.1 | A map of everything a class or function connects to, from network and storage up to the UI | Later |
| 15.2 | Leave out what is unrelated | Later |
| 15.3 | Move from node to node, and open the exact line | Later |
| 15.4 | The DI module, one click away | Later |
| 15.5 | DTOs, entities and models | Later |
