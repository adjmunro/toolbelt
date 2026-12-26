# Module map

Shows the Gradle modules and how they depend on each other. Click one to open its build file.

![The Module Map tool window. The app is on the left, its features next, and the core modules on the right, with arrows between them](images/map.png)

## What it does

- **A box for each module**, with the app on the left and what it depends on to its right. Modules that share the first part of their path, such as `:feature`, have the same tint. Modules of included builds are there too, and those that nothing connects are at the bottom.
- **A plain arrow** is a dependency that a build script declares.
- **A dashed arrow** is one that only the last sync knows, because a convention plugin or some code added it. What a module merely gets through another one has no arrow, and neither has anything where the sync can't tell.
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
| Zoom | ⌘ scroll or pinch. The button at the top fits everything in |
| Find a module | Type any part of its path, or use the arrow keys |
| Do more with one | Right-click for "Open Build File", "Copy Module Path" and "Show Only Connected" |

"Copy Module Path" copies the path that the main build uses, such as `:build-logic:convention`.

## How it works

[`readModuleMap`](src/main/kotlin/nz/adjmunro/toolbelt/modulemap/ModuleMap.kt) asks [`gradlemodel`](../gradlemodel/README.md) for the modules and their dependencies. That needs neither an index nor a sync, and never runs Gradle.

[`layOut`](src/main/kotlin/nz/adjmunro/toolbelt/modulemap/MapLayout.kt) finds a place for everything. It gives each module a column, orders the columns so that few arrows cross, and lines things up. The same modules always give the same map. It is our own code and knows nothing about Swing.

[`MapCanvas`](src/main/kotlin/nz/adjmunro/toolbelt/modulemap/MapCanvas.kt) paints it. When there are more lines in sight than it can draw smoothly in time, they have rough edges while you move, and a smooth picture made in the background replaces them once you stop.

[`ModuleMapPanel`](src/main/kotlin/nz/adjmunro/toolbelt/modulemap/ModuleMapPanel.kt) reads the modules again after a sync, an edit to a script, saved or not, and when files come or go. Reading and layout happen off the EDT. While the tool window is hidden, all it does is remember what the scripts said at the last sync. Switched off, not even that.

With 500 modules and nearly 4,000 dependencies, the layout takes less than 0.1 s. A read takes about 0.2 s once there has been a sync, and up to a second the first time.

## Limits

- **A dependency that a loop, a function or a convention plugin adds is only known after a sync.** If you take it out of the plugin, its dashed arrow stays until the next one.
- **Some of what a plugin adds looks just like what comes through another module, and then it has no arrow.** If a plugin adds `:analytics` to both `:app` and `:feature`, and `:app` uses `:feature`, only `:feature` has a dashed arrow to it. The same goes for what a plugin adds only for run time, or only to the native or Android part of a multiplatform module.
- If a script changes while the IDE is closed or the map is switched off, nobody knows what a plugin added and what was taken out. So its module, and those below it, have no dashed arrows until the next sync.
- A script that you save while a sync is running counts as what that sync saw. If you took something out of it just then, it has a dashed arrow until the next sync.
- A dependency on an included build that a script writes as `group:name` has a dashed arrow.
- A few ways to write a dependency are only understood after a sync, such as a Groovy list of projects.
- Arrows for tests go straight to their module, behind any boxes in between.
- There are eight tints. With more groups than that, some have none.
- A module that nothing depends on is next to the first thing it needs, so a second app can be further to the right.

[Back to Toolbelt](../README.md)
