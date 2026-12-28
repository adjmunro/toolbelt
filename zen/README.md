# Zen mode

Hides everything but your open files. Double Esc turns it on and off.

![The window in zen mode, with only the editor tabs, the code and the title bar](images/zen-mode.png)

## What it does

Zen mode hides the docked tool windows, their buttons, the toolbar, the navigation bar and the status bar. This is the same window before:

![The same window with the Project and Git tool windows, the toolbar and the status bar](images/before.png)

- **Esc twice** turns zen mode on. Twice again turns it off, and everything comes back.
- Each Esc still does its normal job, and both must have nothing to do. One that closes something, such as a popup or the search bar, doesn't count. Nor does one that takes the focus from a tool window back to your code.
- It counts in a project's main window, outside tool windows and terminals. Turning it on also needs an open file.
- With IdeaVim it works from normal mode. An Esc that leaves another mode or cancels something half typed doesn't count, so from insert mode it takes three.
- With no file open it counts in a tool window too, so you can always get out, though never in a terminal.
- A tool window that takes the focus shows, because you asked for it. One that opens in the background, such as Run, stays hidden until you leave.
- Palettes and floating tool windows stay where they are.

Leaving zen mode puts everything back, also after a restart or a crash. What opened in the meantime is there too. If it shares a place with one you had open, the newer one shows, as it would without zen mode.

## Using it

Press Esc twice, or choose View, Appearance, "Toolbelt Zen Mode". To leave, do either again.

It is not the IDE's own "Zen Mode", which is next to it in the menu. That one hides line numbers and more, and has nothing like double Esc.

The other action is "Show or Hide Tool Windows in Zen Mode", which brings them back without leaving, with their buttons, as they were. Neither action has a shortcut, but you can add one in Keymap.

The options are in Settings, Tools, Toolbelt, Zen Mode.

| Setting | Default |
|---|---|
| Double Esc turns zen mode on and off | On |
| Show the toolbar, navigation bar and status bar with the tool windows | Off |
| Hide editor tabs in zen mode | Off |

## How it works

[`ZenMode`](src/main/kotlin/nz/adjmunro/toolbelt/zen/ZenMode.kt) flips the IDE's own settings for the toolbar, the status bar and the buttons. Before it does, [`ZenFile`](src/main/kotlin/nz/adjmunro/toolbelt/zen/ZenFile.kt) writes down how things were, in a small file that exists only while zen mode is on. If the file is there when the IDE starts, zen mode was on when it stopped. [`ZenToolWindows`](src/main/kotlin/nz/adjmunro/toolbelt/zen/ZenToolWindows.kt) keeps the list of hidden tool windows for each project.

[`ZenKeys`](src/main/kotlin/nz/adjmunro/toolbelt/zen/ZenKeys.kt) watches for double Esc whenever the feature is on, and never consumes a key. It has no list of what Esc can close. Instead it asks the IDE's chain of Esc handlers, just before they run, whether any of them has something to do.

Files are read and written off the EDT, except when the plugin is being removed. The changes to the window happen in one event, so you don't see it half done.

## Limits

- In a terminal or console, Esc belongs to the program running there. Click into the editor first, or use the menu, which is the way out when a terminal is all that is open.
- A balloon that closes on any key and then passes the key on still counts.
- If you map Esc to something else in Vim's normal mode, it always has a job and never counts. End the mapping with `<Esc>` and it does. With `nnoremap <Esc> :nohlsearch<CR><Esc>`, the press that clears the highlights counts too.
- If `sethandler` gives Esc to the IDE, Vim never sees it, so a half-typed command isn't noticed.
- Zen mode looks up a few things inside IdeaVim by name. If a new version changes them, double Esc may stop working in Vim until Toolbelt catches up. It was tried with 2.50.
- The Emacs keymap uses Esc as a prefix, so double Esc doesn't work there.
- Updating or removing Toolbelt ends zen mode. A project that was closed in zen mode may then open with its tool windows hidden. Their buttons bring them back.

[Back to Toolbelt](../README.md)
