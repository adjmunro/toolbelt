package nz.adjmunro.toolbelt.verticalmap.picture

import nz.adjmunro.toolbelt.verticalmap.MapCall
import nz.adjmunro.toolbelt.verticalmap.MapSpot
import nz.adjmunro.toolbelt.verticalmap.VerticalMap

/** Something that stands out from the rest of the map: some functions, and the calls between them. */
internal class Path(val spots: Set<MapSpot>, val calls: Set<MapCall>)

/** Follows the calls of a map, from a function up to the screens and down to the data. */
internal class Paths(map: VerticalMap) {
    private val down = map.calls.groupBy { it.from }
    private val up = map.calls.groupBy { it.to }
    private val all = map.calls

    /** What leads to [start] and what it leads to. Never up and down again, or everything would be on the path of everything. */
    fun through(start: Collection<MapSpot>): Path {
        val spots = LinkedHashSet<MapSpot>()
        val calls = LinkedHashSet<MapCall>()
        follow(start, spots, calls) { spot -> up[spot].orEmpty().map { it to it.from } }
        follow(start, spots, calls) { spot -> down[spot].orEmpty().map { it to it.to } }
        return Path(spots, calls)
    }

    /** Only [spots] and what links them. */
    fun between(spots: Collection<MapSpot>): Path = spots.toSet().let { own -> Path(own, all.filterTo(LinkedHashSet()) { it.from in own && it.to in own }) }

    private fun follow(start: Collection<MapSpot>, spots: MutableSet<MapSpot>, calls: MutableSet<MapCall>, next: (MapSpot) -> List<Pair<MapCall, MapSpot>>) {
        val seen = HashSet(start)
        val open = ArrayDeque(seen)
        spots += seen
        while (open.isNotEmpty()) for ((call, spot) in next(open.removeFirst())) {
            calls += call
            if (seen.add(spot)) {
                spots += spot
                open += spot
            }
        }
    }

    /** The nearest in other boxes that [start] leads to, or that lead to it. State and helpers in the same box are on the way. */
    fun next(start: Collection<MapSpot>, isDown: Boolean): Set<MapSpot> {
        val own = start.mapTo(HashSet()) { it.box }
        val found = LinkedHashSet<MapSpot>()
        val seen = HashSet(start)
        val open = ArrayDeque(seen)
        while (open.isNotEmpty()) {
            val spot = open.removeFirst()
            for (other in if (isDown) down[spot].orEmpty().map { it.to } else up[spot].orEmpty().map { it.from }) {
                if (other.box !in own) found += other else if (seen.add(other)) open += other
            }
        }
        return found
    }
}
