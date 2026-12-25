package nz.adjmunro.toolbelt.palette

import java.awt.Rectangle

// Everything that can happen to the palettes. No IDE calls here, so all of it can be tested as is.

/** What the user drags. */
internal sealed interface Cargo {
    /** [from] is the tab it is dragged out of. Null if it comes from the main window or a window of its own. */
    data class ToolWindow(val id: String, val from: Int? = null) : Cargo
    data class Tab(val id: Int) : Cargo
    data class Whole(val palette: Int) : Cargo
}

/** Where it lands. */
internal sealed interface Target {
    /** At [side] of one tool window, or of everything in the tab. */
    data class Edge(val tab: Int, val side: Side, val beside: String? = null, val share: Float = 0.5f) : Target
    data class Strip(val palette: Int, val index: Int) : Target
    data class NewPalette(val bounds: Bounds) : Target

    /** Null sends it to where it was before. */
    data class Main(val side: Side? = null, val split: Boolean = false) : Target
}

private const val CLOSED_KEPT = 10

internal fun PaletteState.update(palette: Int, change: (Palette) -> Palette): PaletteState =
    copy(palettes = palettes.map { if (it.id == palette) change(it) else it })

private fun PaletteState.updateTab(tab: Int, change: (PaletteTab) -> PaletteTab): PaletteState =
    copy(palettes = palettes.map { palette -> palette.copy(tabs = palette.tabs.map { if (it.id == tab) change(it) else it }) })

private fun PaletteState.nextTabId(): Int = (palettes.flatMap { it.tabs }.maxOfOrNull { it.id } ?: 0) + 1

/** Marks it as the one used last. */
internal fun PaletteState.withUsed(palette: Int): PaletteState {
    val last = palettes.maxOfOrNull { it.used } ?: 0
    return update(palette) { it.copy(used = last + 1) }
}

internal fun PaletteState.withNewPalette(bounds: Bounds? = null, tab: PaletteTab = PaletteTab(nextTabId())): PaletteState {
    val id = (palettes.maxOfOrNull { it.id } ?: 0) + 1
    return copy(palettes = palettes + Palette(id, tabs = listOf(tab), bounds = bounds)).withUsed(id)
}

// Tabs

internal fun PaletteState.withNewTab(palette: Int): PaletteState = update(palette) {
    it.copy(tabs = it.tabs + PaletteTab(nextTabId()), selected = it.tabs.size)
}.withUsed(palette)

internal fun PaletteState.withFront(tab: Int): PaletteState {
    val palette = paletteOf(tab) ?: return this
    return update(palette.id) { it.copy(selected = it.tabs.indexOfFirst { t -> t.id == tab }) }.withUsed(palette.id)
}

internal fun PaletteState.withName(tab: Int, name: String): PaletteState = updateTab(tab) { it.copy(name = name.trim()) }

/** A palette that loses its last tab goes too. */
internal fun PaletteState.withoutTab(tab: Int): PaletteState {
    val palette = paletteOf(tab) ?: return this
    val index = palette.tabs.indexOfFirst { it.id == tab }
    val left = palette.tabs.filter { it.id != tab }
    if (left.isEmpty()) return copy(palettes = palettes.filter { it.id != palette.id })
    val selected = if (index < palette.selected) palette.selected - 1 else palette.selected.coerceAtMost(left.lastIndex)
    return update(palette.id) { it.copy(tabs = left, selected = selected) }
}

/** Closed palettes can be opened again. An empty one isn't worth keeping, and neither are ones from long ago. */
internal fun PaletteState.withClosed(palette: Int): PaletteState {
    val closed = withUsed(palette).update(palette) { it.copy(open = false) }
    val kept = closed.palettes.filter { p -> !p.open && p.tabs.any { it.root != null } }.sortedByDescending { it.used }.take(CLOSED_KEPT)
    return closed.copy(palettes = closed.palettes.filter { it.open || it in kept })
}

// Tool windows

internal fun PaletteState.withRoot(tab: Int, change: (Node) -> Node?): PaletteState = updateTab(tab) { it.copy(root = it.root?.let(change)) }

/** Out of every tab of the open palettes. The closed ones keep theirs. */
internal fun PaletteState.withoutToolWindow(id: String): PaletteState =
    open.flatMap { it.tabs }.filter { it.root.cell(id) != null }.fold(this) { state, tab -> state.without(id, tab.id) }

/** A tab that was emptied like this has no reason to stay, unlike one the user has just added. */
private fun PaletteState.without(id: String, tab: Int): PaletteState {
    val left = withRoot(tab) { it.without(listOf(id)) }
    return if (left.tab(tab)?.root == null) left.withoutTab(tab) else left
}

/** Shows it in the front tab of the palette used last, or in a new palette. */
internal fun PaletteState.withToolWindow(id: String, bounds: Bounds? = null): PaletteState {
    val palette = recent.firstOrNull() ?: return withNewPalette(bounds, PaletteTab(nextTabId(), root = Node(id)))
    val tab = palette.front ?: return this
    val size = palette.bounds ?: Bounds(width = 3, height = 2)
    return updateTab(tab.id) { it.copy(root = it.root?.without(listOf(id)).withAdded(id, size.width, size.height)) }.withFront(tab.id)
}

/** Does what the preview promised. [Target.Main] only takes it out. Where it goes is up to [wanted] and the caller. */
internal fun PaletteState.drop(cargo: Cargo, target: Target): PaletteState = when (target) {
    is Target.Main -> when (cargo) {
        is Cargo.ToolWindow -> withoutToolWindow(cargo.id)
        is Cargo.Tab -> tab(cargo.id)?.root.cells.fold(this) { state, cell -> state.withoutToolWindow(cell.id) }
        is Cargo.Whole -> this
    }
    is Target.Edge -> dropBeside(cargo, target)
    is Target.Strip -> dropAsTabs(cargo, target.palette, target.index)
    is Target.NewPalette -> if (isAll(cargo)) this else when (cargo) {
        is Cargo.ToolWindow -> taken(cargo).let { it.withNewPalette(target.bounds, PaletteTab(it.nextTabId(), root = Node(cargo.id))) }
        is Cargo.Tab -> tab(cargo.id)?.let { withoutTab(cargo.id).withNewPalette(target.bounds, it) } ?: this
        is Cargo.Whole -> this
    }
}

/** The palette it is dragged out of. */
internal fun PaletteState.source(cargo: Cargo): Palette? = when (cargo) {
    is Cargo.ToolWindow -> cargo.from?.let(::paletteOf)
    is Cargo.Tab -> paletteOf(cargo.id)
    is Cargo.Whole -> palette(cargo.palette)
}

/** The tool windows that can be seen in it. */
internal fun PaletteState.shown(cargo: Cargo): List<String> = when (cargo) {
    is Cargo.ToolWindow -> listOf(cargo.id)
    is Cargo.Tab -> tab(cargo.id)?.root.cells.filter { it.visible }.map { it.id }
    is Cargo.Whole -> palette(cargo.palette)?.front?.let { shown(Cargo.Tab(it.id)) }.orEmpty()
}

internal fun PaletteState.contents(cargo: Cargo): List<String> = when (cargo) {
    is Cargo.ToolWindow -> listOf(cargo.id)
    is Cargo.Tab -> tab(cargo.id)?.root.cells.map { it.id }
    is Cargo.Whole -> palette(cargo.palette)?.tabs.orEmpty().flatMap { it.root.cells }.map { it.id }
}

/** Whether it is a tab with more than one tool window. Then the main window has no single place for it. */
internal fun PaletteState.isSeveral(cargo: Cargo): Boolean = cargo is Cargo.Tab && contents(cargo).size > 1

/** A new place in the main window, last on that side. Docked, even if it had a window of its own before. */
internal fun Home.dockedAt(side: Side, split: Boolean): Home = Home().let { copy(pane = it.pane, side = side, split = split, order = it.order, type = internalType) }

/** Whether nothing would be left behind. Then its palette only has to move. */
internal fun PaletteState.isAll(cargo: Cargo): Boolean = when (cargo) {
    is Cargo.ToolWindow -> cargo.from != null && isAll(Cargo.Tab(cargo.from)) && tab(cargo.from)?.root.cells.size == 1
    is Cargo.Tab -> paletteOf(cargo.id)?.tabs?.size == 1
    is Cargo.Whole -> true
}

private fun PaletteState.taken(cargo: Cargo.ToolWindow): PaletteState = if (cargo.from == null) this else without(cargo.id, cargo.from)

private fun PaletteState.dropBeside(cargo: Cargo, target: Target.Edge): PaletteState {
    val old = tab(target.tab) ?: return this
    val incoming: Node?
    val rest: PaletteState
    var others = emptyList<PaletteTab>()
    when (cargo) {
        is Cargo.ToolWindow -> {
            // On itself, or the only one in its tab.
            if (cargo.id == target.beside || old.root.cells.map { it.id } == listOf(cargo.id)) return this
            incoming = Node(cargo.id)
            rest = if (cargo.from == target.tab) this else taken(cargo)
        }
        is Cargo.Tab -> {
            if (cargo.id == target.tab) return this
            incoming = tab(cargo.id)?.root
            rest = withoutTab(cargo.id)
        }
        is Cargo.Whole -> {
            val palette = palette(cargo.palette) ?: return this
            if (palette.tabs.any { it.id == target.tab }) return this
            incoming = palette.front?.root
            // Tabs of it that are left over move along, so nothing is lost.
            others = palette.tabs.filter { it.id != palette.front?.id }
            rest = copy(palettes = palettes.filter { it.id != palette.id })
        }
    }
    // The one that arrives counts, except where that would take away what it should land next to.
    val duplicates = incoming.cells.map { it.id }.toSet().intersect(old.root.cells.map { it.id }.toSet())
    val stays = old.root?.without(duplicates - setOfNotNull(target.beside))
    val arrives = incoming?.without(listOfNotNull(target.beside))
    val root = when {
        stays == null -> arrives
        arrives == null -> stays
        else -> stays.join(arrives, target.side, target.beside, target.share)
    }
    val joined = rest.updateTab(target.tab) { it.copy(root = root) }
    val palette = joined.paletteOf(target.tab) ?: return this
    return joined.update(palette.id) { it.copy(tabs = it.tabs + others) }.withFront(target.tab)
}

private fun PaletteState.dropAsTabs(cargo: Cargo, palette: Int, index: Int): PaletteState {
    val into = palette(palette) ?: return this
    // The place in the strip is found again by the tab after it, because taking the cargo out can move it.
    val moving: List<PaletteTab>
    val front: Int
    val rest: PaletteState
    when (cargo) {
        is Cargo.ToolWindow -> {
            // A tab of its own is what it has.
            val from = cargo.from?.let(::tab)
            if (from != null && from.root.cells.size == 1) return dropAsTabs(Cargo.Tab(from.id), palette, index)
            front = nextTabId()
            moving = listOf(PaletteTab(front, root = Node(cargo.id)))
            rest = taken(cargo)
        }
        is Cargo.Tab -> {
            moving = listOf(tab(cargo.id) ?: return this)
            front = cargo.id
            // Not with withoutTab, which would close a palette that only had this one.
            rest = if (into.tabs.any { it.id == cargo.id }) update(palette) { p -> p.copy(tabs = p.tabs.filter { it.id != cargo.id }) } else withoutTab(cargo.id)
        }
        is Cargo.Whole -> {
            if (cargo.palette == palette) return this
            moving = palette(cargo.palette)?.tabs ?: return this
            front = palette(cargo.palette)?.front?.id ?: return this
            rest = copy(palettes = palettes.filter { it.id != cargo.palette })
        }
    }
    val after = into.tabs.drop(index).map { it.id }.filter { id -> moving.none { it.id == id } }
    // An empty tab that was only waiting for something to be dropped has done its job.
    val filled = rest.update(palette) { p ->
        val waiting = p.tabs.filter { !(it.root == null && it.name.isEmpty()) || moving.all { m -> m.root == null } }
        val at = waiting.indexOfFirst { it.id in after }.takeIf { it >= 0 } ?: waiting.size
        p.copy(tabs = waiting.take(at) + moving + waiting.drop(at))
    }
    return filled.withFront(front)
}

/** Turns a window the IDE floats into a palette, so that something can be dropped on it. */
internal fun PaletteState.withPaletteFor(id: String, bounds: Rectangle): PaletteState =
    withNewPalette(Bounds(bounds), PaletteTab(nextTabId(), root = Node(id)))

/** Fixes what can't be right in a file that was edited, or written by a version with a bug. */
internal fun PaletteState.repaired(): PaletteState {
    val tabIds = mutableSetOf<Int>()
    val paletteIds = mutableSetOf<Int>()
    val good = palettes.filter { paletteIds.add(it.id) }.map { palette ->
        val tabs = palette.tabs.filter { tabIds.add(it.id) }.map { it.copy(root = it.root?.repaired()) }
        palette.copy(tabs = tabs, selected = palette.selected.coerceIn(0, maxOf(0, tabs.lastIndex)))
    }
    return copy(palettes = good.filter { it.tabs.isNotEmpty() })
}
