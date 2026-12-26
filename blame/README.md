# Git blame

Shows who last changed the line the caret is on, when, and in which commit.

![Kotlin code with grey text after the caret's line: Mira Okafor, 1 month ago, Describe the tides of one day](images/inline-blame.png)

## What it does

The author, the date and the first line of the commit message appear at the end of the caret's line. Other lines show nothing. A line you have changed says "Uncommitted".

Hold ⌥ to swap between relative and exact dates.

![The same line with an exact date: 27/10/2026, 12:43 pm](images/exact-date.png)

The status bar has the same text. Click it to open the commit in the Git log.

![The status bar with the blame text next to the caret's position](images/status-bar.png)

## Using it

Right-click in the editor for "Copy Commit Ref", which copies the full hash. Right-click the blame text itself for all three actions:

- Copy Commit Ref
- Show Caret Line's Commit in Git Log
- Inline Git Blame, which shows or hides the text in the editor

None has a shortcut. You can give them one in Keymap.

The options are in Settings, Tools, Toolbelt, Git Blame.

| Setting | Default |
|---|---|
| Show at the end of the caret's line | On |
| Show in the status bar | On |
| Author, date, first line of the message | All on |
| Longest message | 60 characters |
| Dates | Relative |

Exact dates follow the IDE's own date format. The colour is in Settings, Editor, Color Scheme, Git Blame.

## How it works

The blame comes from the IDE's Git plugin and shares its cache with the Annotate gutter. [`BlameAnnotations`](src/main/kotlin/nz/adjmunro/toolbelt/blame/BlameAnnotations.kt) asks for it once for each file, in the background, and runs at most two Git processes at a time.

Typing doesn't run Git again. The IDE already tracks how the text differs from `HEAD`, so the module uses that to find which committed line the caret is on. If the IDE hasn't loaded `HEAD`'s text yet, nothing shows until it has, because a guess could name the wrong commit.

[`BlameController`](src/main/kotlin/nz/adjmunro/toolbelt/blame/BlameController.kt) follows the caret, waits a tenth of a second for it to settle, and feeds both the editor and the [status bar](src/main/kotlin/nz/adjmunro/toolbelt/blame/BlameWidget.kt). [`OptionKey`](src/main/kotlin/nz/adjmunro/toolbelt/blame/OptionKey.kt) only counts ⌥ when it is held on its own, so the text stays still during a shortcut such as ⌥←.

## Limits

- New, ignored and binary files have no blame. Neither has a file too large for the IDE to load whole.
- With several carets, only the main one has blame.
- If Git can't blame a file, it is tried again after a minute.

[Back to Toolbelt](../README.md)
