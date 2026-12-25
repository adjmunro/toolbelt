package dev.toolbelt.panel

import com.intellij.openapi.wm.ToolWindowType

// What happens to the tabs, and which tool window belongs where. No IDE calls here, so all of it can be tested as is.

/** The tool window pane of our window. The IDE makes this ID from the window's own. */
internal const val PANEL_PANE = "dock-window-$PANEL_WINDOW"

/** Where the IDE has a tool window right now, or where it should have it. */
internal data class Place(
    val home: Home,
    val visible: Boolean,
    /** Registered and available. The IDE keeps a place for a tool window it doesn't have yet, but can't show it. */
    val ready: Boolean = true,
) {
    val inPanel: Boolean get() = home.pane == PANEL_PANE
    val floats: Boolean get() = home.type == ToolWindowType.FLOATING || home.type == ToolWindowType.WINDOWED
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

// Tabs

internal fun PanelState.updateTab(index: Int, update: (PanelTab) -> PanelTab): PanelState =
    if (index !in tabs.indices) this else copy(tabs = tabs.mapIndexed { i, tab -> if (i == index) update(tab) else tab })

internal fun PanelState.withNewTab(): PanelState {
    val name = generateSequence(1) { it + 1 }.map { "Tab $it" }.first { name -> tabs.none { it.name == name } }
    return copy(tabs = tabs + PanelTab(name), selected = tabs.size)
}

internal fun PanelState.withoutTab(index: Int): PanelState {
    if (index !in tabs.indices) return this
    val left = tabs.filterIndexed { i, _ -> i != index }
    val next = if (index < selected) selected - 1 else selected
    return copy(tabs = left, selected = next.coerceIn(0, maxOf(0, left.lastIndex)))
}

/** The tab that was selected stays selected, wherever it ends up. */
internal fun PanelState.withTabMoved(from: Int, to: Int): PanelState {
    if (from !in tabs.indices || to !in tabs.indices || from == to) return this
    val order = tabs.indices.toMutableList().apply { add(to, removeAt(from)) }
    return copy(tabs = order.map(tabs::get), selected = order.indexOf(selected))
}

// Tool windows in tabs

/** The order that fills a window evenly: two side by side, then the bottom, then the corners. */
private val SPOTS = listOf(
    Spot(Side.LEFT, false), Spot(Side.RIGHT, false), Spot(Side.BOTTOM, false),
    Spot(Side.BOTTOM, true), Spot(Side.LEFT, true), Spot(Side.RIGHT, true),
)

/** Shows [id] in the selected tab. With no spot free it takes over a full one, whose tool window keeps its button. */
internal fun PanelState.withSeat(id: String): PanelState = updateTab(selected) { tab ->
    val others = tab.seats.filter { it.id != id }
    val taken = others.filter { it.visible }.map { it.spot }
    val spot = SPOTS.firstOrNull { it !in taken } ?: SPOTS.first()
    val order = others.filter { it.side == spot.side }.maxOfOrNull { it.order + 1 } ?: 0
    tab.copy(seats = others + Seat(id, spot.side, spot.split, order)).withOnePerSpot(id)
}

internal fun PanelState.withoutSeats(id: String): PanelState =
    copy(tabs = tabs.map { tab -> tab.copy(seats = tab.seats.filter { it.id != id }) })

/** The IDE shows one tool window in a spot. [winner] is the one it showed last. */
private fun PanelTab.withOnePerSpot(winner: String? = null): PanelTab {
    val taken = mutableSetOf<Spot>()
    val shown = seats.sortedBy { it.id != winner }.filter { it.visible && taken.add(it.spot) }.mapTo(mutableSetOf()) { it.id }
    return copy(seats = seats.map { if (it.visible && it.id !in shown) it.copy(visible = false) else it })
}

// Between the tabs and the IDE

internal class Absorbed(val state: PanelState, val opened: String?)

/**
 * Takes over what was done to the tool windows since [before]: dragged in, out or around, opened, hidden.
 * [Absorbed.opened] is a tool window that made its tab come to the front.
 */
internal fun PanelState.absorb(before: Map<String, Place>, now: Map<String, Place>, change: Change = Change.MOVED): Absorbed {
    if (change == Change.REPLACED) return Absorbed(this, null)
    var next = this
    var opened: String? = null

    fun sit(id: String, place: Place, visible: Boolean = place.visible) {
        next = next.updateTab(selected) { tab ->
            val seat = Seat(id, place.home.side, place.home.split, place.home.order, visible)
            tab.copy(seats = if (tab.seat(id) == null) tab.seats + seat else tab.seats.map { if (it.id == id) seat else it })
        }
    }

    for ((id, place) in now) {
        // Keeps its seat until it turns up.
        if (!place.ready) continue
        val was = before[id]
        val justCame = was == null || !was.ready
        val seat = next.current?.seat(id)
        when {
            // Someone chose Float or Window for it. It stays on screen, but not here.
            place.inPanel && place.floats -> next = next.withoutSeats(id)

            place.inPanel -> when {
                seat != null -> {
                    val seen = if (change == Change.ALL_HIDDEN) seat.visible else place.visible
                    if (justCame && !place.visible) Unit else sit(id, place, seen)
                }
                next.holds(id) -> if (place.visible) opened = id
                // Dragged in.
                was?.inPanel != true -> sit(id, place)
            }

            !next.holds(id) -> Unit

            // The IDE puts one it doesn't know yet in the main window.
            justCame -> if (place.visible) {
                if (seat == null) opened = id else next = next.updateTab(selected) { it.shown(id) }
            }

            // Never got here, so this isn't somebody taking it away.
            was?.inPanel != true -> Unit

            // Dragged out.
            place.visible || place.home.button -> next = next.withoutSeats(id).let { s -> s.copy(homes = s.homes.filter { it.id != id }) }

            // Its button was removed.
            seat != null -> next = next.updateTab(selected) { tab -> tab.copy(seats = tab.seats.filter { it.id != id }) }
        }
    }

    opened?.let { id ->
        // It showed up in this tab first, and whatever it pushed aside there was not hidden by the user.
        val spot = now.getValue(id).home.spot
        val aside = next.current?.seats.orEmpty().filter { it.spot == spot && !it.visible && before[it.id]?.visible == true }
        for (seat in aside) next = next.updateTab(selected) { it.shown(seat.id) }
        val index = next.tabs.indexOfFirst { it.seat(id) != null }
        next = next.copy(selected = index).updateTab(index) { it.shown(id) }
    }
    return Absorbed(next.updateTab(next.selected) { it.withOnePerSpot(opened) }, opened)
}

private fun PanelTab.shown(id: String): PanelTab =
    copy(seats = seats.map { if (it.id == id) it.copy(visible = true) else it }).withOnePerSpot(id)

/** Notes where the tool windows of all tabs live outside the panel, before they are moved into it. */
internal fun PanelState.withHomes(before: Map<String, Place>, now: Map<String, Place>): PanelState {
    val ids = tabs.flatMapTo(mutableSetOf()) { tab -> tab.seats.map { it.id } }
    val found = homes.associateByTo(LinkedHashMap()) { it.id }
    for (id in ids) {
        val place = now[id] ?: continue
        val was = before[id]
        when {
            // It has only just been registered, so the IDE's place for it is a default and ours is what the user chose.
            !place.inPanel -> if (id !in found || was?.ready == true) found[id] = place.home
            id !in found && was != null && !was.inPanel -> found[id] = was.home
        }
    }
    return copy(homes = found.values.toList())
}

/** Forgets the homes of tool windows that are back in them. */
internal fun PanelState.withoutOldHomes(): PanelState = copy(homes = if (open) homes.filter { holds(it.id) } else emptyList())

/**
 * Where the tool windows should be now. Only names the ones that are in a tab or have to leave the panel.
 *
 * One that is only in another tab waits in the panel, hidden and without a button. Opened from anywhere, it appears in
 * the panel and not in the main window first.
 */
internal fun PanelState.wanted(now: Map<String, Place>): Map<String, Place> = buildMap {
    for ((id, place) in now) {
        val tab = if (open) current?.takeIf { it.seat(id) != null } ?: tabs.firstOrNull { it.seat(id) != null } else null
        val seat = tab?.seat(id)
        if (seat != null) {
            val here = tab === current
            // The sizes are for the day it is dragged out. The panel has its own.
            val old = home(id) ?: Home()
            val home = Home(
                id, PANEL_PANE, seat.side, seat.split, seat.order, old.weight, old.sideWeight, button = here,
            )
            put(id, Place(home, visible = here && seat.visible && place.ready, ready = place.ready))
        } else if (place.inPanel || home(id) != null) {
            // Without a record, the same side of the main window is the best guess.
            val home = home(id) ?: Home(id, side = place.home.side, split = place.home.split)
            put(id, if (place.floats && place.inPanel) {
                place.copy(home = home.copy(type = place.home.type))
            } else {
                place.copy(home = home, visible = false)
            })
        }
    }
}
