# Palettes

Separate windows that each hold several tool windows, with tabs.

![A palette with the Structure and Gradle tool windows side by side, and a second tab for Git](images/joined.png)

## What it does

The IDE can float a tool window, but each gets a window of its own. A palette holds as many as you like, in any arrangement of splits. It has no editor. Each tab remembers its tool windows, where they sit and how large they are. A project can have several palettes, and they come back when you open it again.

**Drag windows together.** These are two palettes:

![Two separate palettes, one with Structure and Git tabs, the other with Gradle](images/apart.png)

Drag one onto the other, and a coloured area shows where it will land. Here Gradle is about to go to the right of Structure. Drop it in the middle or on the tabs to make it a tab instead.

![The Gradle palette being dragged over the other one, whose right half is blue](images/drag.png)

**Pull them apart.** Drag a tool window out by its header, or a tab by its label. Over nothing it becomes a palette of its own. Over the main window it docks there.

The space left of the tabs is for the macOS window buttons, which these pictures can't show.

## Using it

- **Open one:** Window, Palettes, New Palette. In a project that never had one, this brings back the last palettes you used anywhere.
- **Fill it:** drag a tool window in by its header or button, or right-click its header and choose "Move to Palette". "Move Back to Main Window" does the opposite.
- **While dragging:** ⇧ moves a window without joining it, and Esc cancels.
- **Hide a tool window** in a palette and its space closes up. Its shortcut brings it back to the same place.
- **Close a palette** and its tool windows go back to the main window. Window, Palettes reopens any of the last ten.

There is no settings page. The menu has New Palette, Next Palette Tab, Previous Palette Tab and Close Palette. Right-click a tab for New Tab, Rename…, Move Left, Move Right and Close Tab. In Keymap those are called New Palette Tab, Rename Palette Tab…, Move Palette Tab Left, Move Palette Tab Right and Close Palette Tab. None has a shortcut.

## How it works

[`PaletteState`](src/main/kotlin/nz/adjmunro/toolbelt/palette/PaletteState.kt) describes what the palettes should look like, as plain data. Each tab is a [tree of splits](src/main/kotlin/nz/adjmunro/toolbelt/palette/Tree.kt). After any change, [`Palettes`](src/main/kotlin/nz/adjmunro/toolbelt/palette/Palettes.kt) makes the windows match that description. A change you make with one of the IDE's own shortcuts goes into the description first, so both ways end up the same.

The IDE has only one of each tool window, so a palette moves the real one. The state remembers where each came from. Everything goes back before a project closes, so the IDE's own layout never depends on the plugin. [`ToolWindows`](src/main/kotlin/nz/adjmunro/toolbelt/palette/ToolWindows.kt) does the moving.

[`Dragging`](src/main/kotlin/nz/adjmunro/toolbelt/palette/Dragging.kt) listens to the event queue, because a drag can start in parts of the IDE that aren't ours. [`Landing`](src/main/kotlin/nz/adjmunro/toolbelt/palette/Landing.kt) works out from the pointer where something would land. Tool windows and their windows belong to the EDT, so this module does its work there.

## Limits

- If the same tool window is in several tabs, it moves to the one you look at.
- Moving tool windows needs internal API. If a new version of the IDE changes it, palettes stop with a message and the tool windows go back to the main window.

[Back to Toolbelt](../README.md)
