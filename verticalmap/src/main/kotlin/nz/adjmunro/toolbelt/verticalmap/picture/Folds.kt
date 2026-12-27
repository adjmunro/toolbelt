package nz.adjmunro.toolbelt.verticalmap.picture

import nz.adjmunro.toolbelt.verticalmap.MANY_BOXES
import nz.adjmunro.toolbelt.verticalmap.MapBox
import nz.adjmunro.toolbelt.verticalmap.MapFunction
import nz.adjmunro.toolbelt.verticalmap.MapSpot
import nz.adjmunro.toolbelt.verticalmap.Part
import nz.adjmunro.toolbelt.verticalmap.VerticalMap

/**
 * What is hidden while there is too much on a map. Boxes go by their names. It never changes, and what a click opens is a
 * new one.
 */
internal class Folds private constructor(
    private val map: VerticalMap,
    private val around: Neighbours,
    /** What would be hidden if nobody had opened anything. */
    private val first: Hidden,
    private val opened: Opened,
) {
    /** The boxes of a part that are all in one, and those behind a closed box. */
    private class Hidden(val folded: Map<Part, Set<String>>, val boxes: Set<String>)

    private data class Opened(val parts: Set<Part> = emptySet(), val boxes: Set<String> = emptySet(), val lists: Set<String> = emptySet())

    /** Those of a part that are all in one box, such as "25 screens". */
    val folded: Map<Part, Set<String>> = first.folded - opened.parts

    /** Those behind a closed box. */
    val hidden: Set<String> = first.boxes - opened.boxes

    /** For each box that is closed, how many are behind it, near or far. A folded part goes by the name of [groupOf]. */
    val behind: Map<String, Int> = if (hidden.isEmpty()) emptyMap() else around.names.filter { it !in hidden }.groupBy(::shownAs)
        .mapValues { (_, members) -> levelsBehind(members).sumOf { it.size } }.filterValues { it > 0 }

    /** The box that stands for [name]: itself, or the one that its part is folded into. Null if it is hidden. */
    fun placeOf(name: String): String? = if (name in hidden) null else shownAs(name)

    private fun shownAs(name: String) = folded.entries.firstOrNull { name in it.value }?.let { groupOf(it.key) } ?: name

    /** The functions that [box] lists. The first of them if there are a great many, and always those that the map starts from. */
    fun listed(box: MapBox): List<MapFunction> {
        if (box.functions.size <= MOST_LISTED || box.name in opened.lists) return box.functions
        val starts = box.functions.filter { MapSpot(box.name, it.name) in map.startsAt }.take(LISTED)
        val kept = (starts + box.functions).distinct().take(LISTED).toSet()
        return box.functions.filter { it in kept }
    }

    /** A click on "+12" or on "25 screens". If a great many are behind it, only the nearest come. */
    fun open(name: String): Folds {
        val part = folded.keys.firstOrNull { groupOf(it) == name }
        if (part != null) return with(opened.copy(parts = opened.parts + part))
        val nearest = LinkedHashSet<String>()
        for (level in levelsBehind(listOf(name))) {
            if (nearest.isNotEmpty() && nearest.size + level.size > MANY_BOXES) break
            nearest += level
        }
        return showing(nearest)
    }

    /** Lists every function of [box]. */
    fun listAll(box: String): Folds = with(opened.copy(lists = opened.lists + box))

    /** Opens whatever [spot] is in or behind. */
    fun openTo(spot: MapSpot): Folds {
        val name = spot.box
        folded.entries.firstOrNull { name in it.value }?.let { return open(groupOf(it.key)).openTo(spot) }
        if (name in hidden) {
            // From there back to the first box in sight, and then forward again.
            val nearest = around.levels(listOf(name)).flatten().firstOrNull { it !in hidden } ?: return showing(listOf(name)).openTo(spot)
            return (if (shownAs(nearest) != nearest) showing(levelsBehind(listOf(nearest)).first()) else open(nearest)).openTo(spot)
        }
        val box = map.boxes.firstOrNull { it.name == name } ?: return this
        return if (spot.function == null || listed(box).any { it.name == spot.function }) this else listAll(name)
    }

    private fun showing(names: Collection<String>) = with(opened.copy(boxes = opened.boxes + names))

    private fun with(opened: Opened) = Folds(map, around, first, opened)

    /** With what was opened in [before], which is the same map drawn earlier. */
    fun openedLike(before: Folds) = with(before.opened)

    /** What [from] leads to, one step further in each list, for as long as it is hidden. */
    private fun levelsBehind(from: Collection<String>): List<List<String>> = around.levels(from) { it in hidden }.drop(1)

    /** Which boxes have an arrow between them. */
    private class Neighbours(map: VerticalMap) {
        val names: List<String> = map.boxes.map { it.name }
        private val of: Map<String, List<String>> = map.arrows.flatMap { listOf(it.from to it.to, it.to to it.from) }.groupBy({ it.first }, { it.second }).mapValues { it.value.distinct().sorted() }

        operator fun get(name: String): List<String> = of[name].orEmpty()

        fun levels(from: Collection<String>, isFollowed: (String) -> Boolean = { true }): List<List<String>> {
            val seen = from.toHashSet()
            return generateSequence(from.toList()) { level -> level.flatMap(::get).filter { isFollowed(it) && seen.add(it) }.sorted().ifEmpty { null } }.toList()
        }
    }

    companion object {
        /** With more screens or ViewModels than this, they fold. */
        const val MOST_ALIKE = 8

        /** With more functions than this, a box only lists the first [LISTED]. */
        const val MOST_LISTED = 12
        const val LISTED = 10

        fun groupOf(part: Part) = "folded $part"

        fun of(map: VerticalMap): Folds {
            val around = Neighbours(map)
            val starts = map.startsAt.mapTo(LinkedHashSet()) { it.box }
            val folded = listOf(Part.UI, Part.VIEW_MODEL).associateWith { part -> map.boxes.filter { it.part == part }.map { it.name } }
                .filterValues { it.size > MOST_ALIKE }.mapValues { it.value.toSet() - starts }
            return Folds(map, around, Hidden(folded, around.names.toSet() - shownAtFirst(map, around, folded, starts)), Opened())
        }

        private fun shownAtFirst(map: VerticalMap, around: Neighbours, folded: Map<Part, Set<String>>, starts: Set<String>): Set<String> {
            fun groupOf(name: String) = folded.entries.firstOrNull { name in it.value }
            fun fits(shown: Collection<String>) = shown.mapTo(HashSet()) { groupOf(it)?.key ?: it }.size <= MANY_BOXES
            if (fits(around.names)) return around.names.toSet()

            // Nothing could open what no arrow leads to.
            val from = starts + (around.names - around.levels(starts).flatten().toSet())
            // A folded part is there with everything in it, or not at all.
            fun nextTo(name: String) = around[name].flatMap { groupOf(it)?.value ?: setOf(it) }

            // First the repositories that are only there because another one asks them. They have a map of their own.
            val closed = map.repositoriesOfOthers() - starts
            fun spread(limit: (Set<String>) -> Boolean): LinkedHashSet<String> {
                val shown = LinkedHashSet(from)
                val open = ArrayDeque(from)
                while (open.isNotEmpty()) {
                    val next = open.removeFirst()
                    if (next in closed) continue
                    val more = nextTo(next) - shown
                    if (more.isEmpty() || !limit(shown + more)) continue
                    shown += more
                    open += more
                }
                return shown
            }
            spread { true }.let { if (fits(it)) return it }

            // Then those furthest away. From the start outwards, each box opens for as long as there is room for what it leads to.
            val shown = spread(::fits)
            // One that leads to more than all the room there is would show nothing. Then those with the most to do with the rest.
            for (name in shown.toList()) {
                if (name in closed || shown.size > MANY_BOXES / 2) continue
                for (next in around[name].sortedWith(compareBy({ -around[it].size }, { it }))) {
                    val more = groupOf(next)?.value ?: setOf(next)
                    if (fits(shown + more)) shown += more
                }
            }
            return shown
        }

        /** A repository has a way to the data of its own, which tells it from a use case. If the two share an interface, one wraps the other. */
        private fun VerticalMap.repositoriesOfOthers(): Set<String> {
            val byName = boxes.associateBy { it.name }
            val callers = arrows.groupBy({ it.to }, { byName.getValue(it.from) })
            val called = arrows.groupBy({ it.from }, { byName.getValue(it.to) })
            fun isRepository(box: MapBox) = box.isAskedByViewModels && called[box.name].orEmpty().any { it.part == Part.END || !it.isAskedByViewModels }
            return boxes.filter { box ->
                val askedBy = callers[box.name].orEmpty()
                box.part == Part.MIDDLE && box.isAskedByViewModels && askedBy.isNotEmpty() &&
                    askedBy.all { it.part == Part.MIDDLE && isRepository(it) && it.interfaces.none(box.interfaces::contains) }
            }.mapTo(LinkedHashSet()) { it.name }
        }
    }
}
