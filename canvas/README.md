# Canvas

What the [module map](../modulemap/README.md) and the [vertical map](../verticalmap/README.md) have in common, so that they feel the same. It is shared code and not a feature, so it has no switch.

- [`ItemCanvas`](src/main/kotlin/nz/adjmunro/toolbelt/canvas/ItemCanvas.kt) shows a drawing and lets you move around in it: dragging, scrolling, zooming, fitting in, pointing, selecting and the arrow keys. It keeps your place when the drawing changes, and gives screen readers a list of what is on it. Each map says what its items look like, what a click does and where the arrow keys go.
- [`PinchZoom`](src/main/kotlin/nz/adjmunro/toolbelt/canvas/PinchZoom.kt) is for pinching. The IDE looks for it around the component under the pointer, so the panel that a canvas is in hands it on. That works in a docked tool window, a palette and a tool window in its own window, but not in a floating one, which the IDE doesn't listen to, or in the "Undock" view mode, where the IDE gives the pinch to the editor behind.
- [`ZoomActions`](src/main/kotlin/nz/adjmunro/toolbelt/canvas/ZoomActions.kt) has the zoom buttons and their keys, ⌘+ and ⌘- on macOS and Ctrl elsewhere. The keys are only the canvas's, as the keymap folds code with them.
- [`Drawing`](src/main/kotlin/nz/adjmunro/toolbelt/canvas/Drawing.kt) is what a map hands over: items with a place and a name, and lines. It never changes, so it can be made off the EDT.
- [`CanvasPainter`](src/main/kotlin/nz/adjmunro/toolbelt/canvas/CanvasPainter.kt) paints arrows, plain, dashed and dotted. With more lines in sight than it can draw smoothly in time, they have rough edges while you move, and a smooth picture made in the background replaces them once you stop.
- [`MapColors`](src/main/kotlin/nz/adjmunro/toolbelt/canvas/MapColors.kt) has the tints, and takes everything else from the theme.
- [`CanvasSpeedSearch`](src/main/kotlin/nz/adjmunro/toolbelt/canvas/CanvasSpeedSearch.kt) jumps to what you type.
- [`Layers`](src/main/kotlin/nz/adjmunro/toolbelt/canvas/Layers.kt) has two steps that both layouts need. The layouts themselves belong to the maps.

The tests are in the two maps, where all of this is used through real mouse and key events.

[Back to Toolbelt](../README.md)
