# Module map

Shows the Gradle modules and how they depend on each other. Click one to open its build file.

![The Module Map tool window. The app is on the left, its features next, and the core modules on the right, with arrows between them](images/map.png)

## What it does

- **A box for each module**, with the app on the left and what it depends on to its right. Modules that share the first part of their path, such as `:feature`, have the same tint. Modules of included builds are there too, and those that nothing connects are at the bottom.
- **A plain arrow** is a dependency that a build script declares.
- **A dashed arrow** is one that only the last sync knows, because a convention plugin or some code added it. It has no arrow if the module can get to it another way.
- **A dotted arrow** is a dependency for tests. These are hidden until you turn on "Show Test Dependencies" at the top of the tool window. Turning them on moves no boxes.

Point at a module or select it, and its arrows and the modules at the other ends stand out.

![:feature:search:impl is selected. Its arrows are blue, the one to :core:analytics is dashed, the one to :core:testing is dotted, and the rest has faded](images/selected.png)

"Show Only Connected" leaves the selected module, everything it depends on and everything that depends on it, near or far.

![The same map with only what is connected to :core:network](images/only-connected.png)

It is a tool window like any other, so it can sit in a [palette](../palette/README.md), on another screen if you like.

![A palette with the Module Map on the left and Gradle Files on the right](images/in-a-palette.png)

## Using it

Open it with View, Tool Windows, Module Map, or its button at the bottom left. It is only there in Gradle projects.

| To | Do this |
|---|---|
| Open a build file | Click the module. Double click or Enter goes to the editor as well |
| Move around | Drag, or scroll. With ⇧ you scroll sideways |
| Zoom | ⌘ scroll, pinch, ⌘+ and ⌘-, or the buttons at the top: out, in, actual size and fit everything in. The buttons and keys keep the selected box in place while its centre is in sight, and otherwise the middle. "Actual Size" then goes to the box nearest the middle |
| Find a module | Type any part of its path, or use the arrow keys |
| Do more with one | Right-click for "Open Build File", "Copy Module Path" and "Show Only Connected" |

"Copy Module Path" copies the path that the main build uses, such as `:build-logic:convention`.

## How it works

[`readModuleMap`](src/main/kotlin/nz/adjmunro/toolbelt/modulemap/ModuleMap.kt) asks [`gradlemodel`](../gradlemodel/README.md) for the modules and their dependencies. That needs neither an index nor a sync, and never runs Gradle.

[`layOut`](src/main/kotlin/nz/adjmunro/toolbelt/modulemap/MapLayout.kt) finds a place for everything. It gives each module a column, orders the columns so that few arrows cross, and lines things up. The same modules always give the same map. It is our own code and knows nothing about Swing.

[`MapCanvas`](src/main/kotlin/nz/adjmunro/toolbelt/modulemap/MapCanvas.kt) paints it. Moving, zooming, selecting and typing come from [`canvas`](../canvas/README.md), which the vertical map uses too. When there are more lines in sight than it can draw smoothly in time, they have rough edges while you move, and a smooth picture made in the background replaces them once you stop.

[`ModuleMapPanel`](src/main/kotlin/nz/adjmunro/toolbelt/modulemap/ModuleMapPanel.kt) reads the modules again after a sync, an edit to a script, saved or not, and when files come or go. Reading and layout happen off the EDT. While the tool window is hidden, it only makes sure that it knows what the scripts said at the last sync. Switched off, it does nothing.

With 500 modules and nearly 4,000 dependencies, the layout takes less than 0.1 s. A read takes about 0.03 s, 0.1 s right after a sync, and up to a second the first time.

## Limits

- **A dependency that a loop, a function or a convention plugin adds is only known after a sync.** If you take it out of the plugin, its dashed arrow stays until the next one.
- **What a plugin adds has no arrow if the module can get to it another way.** The sync doesn't tell the two apart. If a plugin adds `:analytics` to both `:app` and `:feature`, and `:app` uses `:feature`, only `:feature` has a dashed arrow to it.
- **If a script changed while the IDE was closed or the map was switched off**, nobody knows whether a plugin adds something or someone has just taken it out of the script. Then its module, and those below it, may have dashed arrows missing. The map says "Sync to see what plugins add", and a click on that starts a sync. The same can happen in the first seconds after a project opens.
- If you save a script while a sync is running, the map takes it for what that sync saw. Something you took out just then has a dashed arrow until the next sync.
- A dependency on an included build that a script writes as `group:name` has a dashed arrow.
- A few ways to write a dependency are only understood after a sync, such as a Groovy list of projects.
- Arrows for tests go straight to their module, behind any boxes in between.
- There are eight tints. With more groups than that, some have none.
- A module that nothing depends on is next to the first thing it needs, so a second app can be further to the right.

[Back to Toolbelt](../README.md)
