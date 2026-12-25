package nz.adjmunro.toolbelt.palette

import com.intellij.openapi.wm.ToolWindowType

// Which tool window belongs where, and what it means when one isn't there any more. No IDE calls here either.

private const val PANE_PREFIX = "toolbelt-palette:"

/** Each cell is a tool window pane of its own to the IDE. The ID says which cell, so a saved one still means something. */
internal fun paneOf(tab: Int, toolWindow: String): String = "$PANE_PREFIX$tab:$toolWindow"

/** Where the IDE has a tool window right now, or where it should have it. */
internal data class Place(
    val home: Home,
    val visible: Boolean,
    /** Registered and available. The IDE keeps a place for a tool window it doesn't have yet, but can't show it. */
    val ready: Boolean = true,
) {
    val inPalette: Boolean get() = home.pane.startsWith(PANE_PREFIX)
    val floats: Boolean get() = home.type == ToolWindowType.FLOATING || home.type == ToolWindowType.WINDOWED

    /** The tab whose cell it is in, if it is in one. */
    val tab: Int? get() = if (inPalette) home.pane.removePrefix(PANE_PREFIX).substringBefore(':').toIntOrNull() else null
}

/** Why the layout may differ from what we last set up. */
internal enum class Change {
    /** Someone moved, opened or hid something. */
    MOVED,

    /** The whole layout was replaced, as "Restore Default Layout" does. That is about the main window. */
    REPLACED,

    /** "Hide All Tool Windows", which a double click on an editor tab also does. It is meant to make room for code. */
    ALL_HIDDEN,
}

internal class Absorbed(val state: PaletteState, val opened: String?)

/**
 * Takes over what was done to the tool windows since [before] by anything but a drag: opened, hidden, moved by a menu.
 * [Absorbed.opened] is one that made its tab come to the front or its cell come back.
 */
internal fun PaletteState.absorb(before: Map<String, Place>, now: Map<String, Place>, change: Change = Change.MOVED): Absorbed {
    if (change == Change.REPLACED) return Absorbed(this, null)
    var next = this
    var opened: String? = null
    for ((id, place) in now) {
        // Keeps its cell until it turns up.
        if (!place.ready || !next.holds(id)) continue
        val was = before[id]
        val justCame = was == null || !was.ready
        val tab = place.tab
        when {
            // Someone chose Float or Window for it. It stays on screen, but not here.
            place.inPalette && place.floats -> next = next.withoutToolWindow(id)

            tab != null -> {
                val shows = next.paletteOf(tab)?.front?.id == tab && next.tab(tab)?.root.cell(id)?.visible == true
                when {
                    place.visible && !shows -> {
                        next = next.withFront(tab).withRoot(tab) { it.withVisible(id, true) }
                        opened = id
                    }
                    !place.visible && shows && !justCame && was.visible && change != Change.ALL_HIDDEN ->
                        next = next.withRoot(tab) { it.withVisible(id, false) }
                }
            }

            // The IDE puts one that it doesn't know yet in the main window.
            justCame -> if (place.visible) {
                val cell = next.cellFor(id) ?: continue
                next = next.withFront(cell).withRoot(cell) { it.withVisible(id, true) }
                opened = id
            }

            // Moved to the main window by a menu. One that never got here wasn't taken away by anyone.
            was.inPalette && (place.visible || place.home.button) ->
                next = next.withoutToolWindow(id).let { s -> s.copy(homes = s.homes.filter { it.id != id }) }

            // "Remove from Sidebar". There is no sidebar here, so it is the same as hiding it.
            was.inPalette && was.visible -> was.tab?.let { t -> next = next.withRoot(t) { it.withVisible(id, false) } }
        }
    }
    return Absorbed(next, opened)
}

/**
 * The tab in whose cell a tool window belongs. The IDE has only one of each, so out of several the palette used last has
 * it, and a tab that shows it comes before one that doesn't.
 */
internal fun PaletteState.cellFor(id: String): Int? {
    val fronts = recent.mapNotNull { it.front }.filter { it.root.cell(id) != null }
    return (fronts.firstOrNull { it.root.cell(id)?.visible == true } ?: fronts.firstOrNull()
        ?: recent.flatMap { it.tabs }.firstOrNull { it.root.cell(id) != null })?.id
}

/** Notes where the tool windows of the open palettes live outside them, before they are moved in. */
internal fun PaletteState.withHomes(before: Map<String, Place>, now: Map<String, Place>): PaletteState {
    val found = homes.associateByTo(LinkedHashMap()) { it.id }
    for ((id, place) in now) {
        if (!holds(id)) continue
        // One that has only just been registered is in the IDE's default place, and ours is what the user chose.
        if (!place.inPalette && (id !in found || before[id]?.ready == true)) found[id] = place.home
    }
    return copy(homes = found.values.toList())
}

/** Forgets the homes of tool windows that are back in them. */
internal fun PaletteState.withoutOldHomes(): PaletteState = copy(homes = homes.filter { holds(it.id) })

/**
 * Where the tool windows should be now. Only names the ones that are in a palette or have to leave one.
 *
 * One that no front tab shows waits in its cell, hidden. Opened from anywhere, it appears there and not in the main
 * window first.
 *
 * [guess] says where one goes home to that has no home on record.
 */
internal fun PaletteState.wanted(now: Map<String, Place>, guess: (String) -> Home): Map<String, Place> = buildMap {
    for ((id, place) in now) {
        val tab = cellFor(id)
        val home = home(id)
        if (tab != null) {
            val shows = paletteOf(tab)?.front?.id == tab && tab(tab)?.root.cell(id)?.visible == true
            // The sizes are for the day it goes home. In here the cell decides.
            val old = home ?: Home()
            put(id, Place(Home(id, paneOf(tab, id), weight = old.weight, sideWeight = old.sideWeight), shows && place.ready, place.ready))
        } else if (place.inPalette || home != null) {
            val back = home ?: guess(id)
            put(id, if (place.floats && place.inPalette) place.copy(home = back.copy(type = place.home.type)) else place.copy(home = back, visible = false))
        }
    }
}
