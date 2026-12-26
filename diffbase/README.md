# Diff base

Shows in the editor and the project tree what you changed since a commit or branch that you pick.

![A Kotlin class compared with main. New lines are green, changed words a stronger green, and the old lines appear above them in red](images/editor.png)

## What it does

In the editor, new and changed lines have a green background, with the changed words in a stronger green. Deleted lines, and the old version of changed ones, appear in red above. They aren't part of the file. The scrollbar has marks too.

The comparison uses the text in the editor, so uncommitted and unsaved changes always count. The IDE's own gutter marks still compare with the last commit. In the picture, only line 9 has one, so only that line is uncommitted.

In the project tree, new files are green, changed ones have a colour of their own, and folders with changes get a tint. Files that only the base has are red. Double-click one to read it.

<p>
<img src="images/project-tree.png" width="368" alt="The project tree. TideAlerts.kt is red because only the other branch has it, CacheFile is green because it is new, and TideCache is yellow-green because it changed">
<img src="images/switcher.png" width="330" alt="The switcher, with Off, Uncommitted Changes, Stack Parent, Commit by Hash, recent bases and local branches">
</p>

## Using it

It is off until you pick a base. Click "Diff: off" in the status bar.

| Base | Compares with |
|---|---|
| Uncommitted Changes | The last commit |
| Stack Parent | The branch below yours, see below |
| Commit by Hash… | A commit, tag or any other revision |
| A branch | The commit where your branch forked from it |
| A branch, Direct (→ on the branch) | The tip of that branch, for two parallel branches |

You can also right-click a commit in the Git log and choose "Highlight Changes Since This Commit", or a branch and choose "Highlight Changes Since Fork". Each branch remembers its own base.

These actions have no shortcut. You can give them one in Keymap:

- Highlight Changes Since Diff Base, which turns it off and on again
- Switch Diff Base…
- Next Difference from Diff Base
- Previous Difference from Diff Base

The options are in Settings, Tools, Toolbelt, Diff Base.

| Setting | Default |
|---|---|
| Show deleted and old lines in red above the new ones | On |
| Highlight the changed words within a line | On |
| Show marks on the scrollbar | On |
| Colour changed files and their folders | On |
| Show deleted files in red | On |
| Skip files larger than | 1000 KB |

The colours are in Settings, Editor, Color Scheme, Toolbelt Diff Base.

## How it works

[`BaseResolver`](src/main/kotlin/nz/adjmunro/toolbelt/diffbase/BaseResolver.kt) turns your choice into a commit. For a stack parent it takes the first of these that gives an answer:

1. the parent that Graphite recorded
2. the parent that gh stack recorded
3. the nearest local branch below yours
4. the default branch

The switcher and the status bar's tooltip say which one it was. [`StackRecords`](src/main/kotlin/nz/adjmunro/toolbelt/diffbase/StackRecords.kt) reads the files those tools leave in the Git folder and never runs the tools.

[`DiffBaseSession`](src/main/kotlin/nz/adjmunro/toolbelt/diffbase/DiffBaseSession.kt) has one background worker for all Git commands. Events such as a save or a commit only mark a repository as due for another look. Git compares against [a private copy of the index](src/main/kotlin/nz/adjmunro/toolbelt/diffbase/GitIndexCopy.kt), so it can't hold a lock while you run a command yourself.

For an open file, [`LineDiff`](src/main/kotlin/nz/adjmunro/toolbelt/diffbase/LineDiff.kt) compares the editor's text with the base's, using the IDE's own diff engine. [`EditorDecorations`](src/main/kotlin/nz/adjmunro/toolbelt/diffbase/EditorDecorations.kt) draws the result.

## Limits

- It never fetches. A remote branch is as recent as your last fetch.
- While a base is in use, its colours replace the IDE's version control colours in the tree.
- During a rebase, a stack parent or a fork point stays where it was until the rebase is over.
- If Graphite's database has changes that aren't written to the main file yet, its record is skipped, because an old parent is worse than none.

[Back to Toolbelt](../README.md)
