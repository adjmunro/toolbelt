package nz.adjmunro.toolbelt.verticalmap.picture

import nz.adjmunro.toolbelt.verticalmap.Conversion
import nz.adjmunro.toolbelt.verticalmap.MapData
import nz.adjmunro.toolbelt.verticalmap.Part
import nz.adjmunro.toolbelt.verticalmap.VerticalMap

/** A data class in the strip along the bottom. */
internal class StripEntry(
    val data: MapData,
    /** Whether it is made from the one before it. */
    val isMadeFromLast: Boolean,
)

/**
 * The data classes in groups of those that belong together, each from network to UI as far as the map shows it: what the
 * network gives, what storage keeps, and then what is used furthest from the UI.
 *
 * Two belong together if there is a function that turns one into the other. As not every app has those, they also do if they
 * are named alike: `NetworkTopic`, `TopicEntity`, `Topic` and `FollowableTopic`.
 */
internal fun stripOf(map: VerticalMap, conversions: Set<Conversion>): List<List<StripEntry>> {
    val ranks = ranks(map)
    val data = map.data.sortedWith(compareBy({ ranks.getValue(it) }, { it.name }))
    val cores = data.associateWith { core(shortName(it.name)) }
    fun belong(a: MapData, b: MapData) = Conversion(a.name, b.name) in conversions || Conversion(b.name, a.name) in conversions ||
        cores.getValue(a).endsWith(cores.getValue(b)) || cores.getValue(b).endsWith(cores.getValue(a))

    val left = data.toMutableList()
    val groups = ArrayList<List<StripEntry>>()
    while (left.isNotEmpty()) {
        val group = arrayListOf(left.removeFirst())
        while (true) {
            val more = left.filter { one -> group.any { belong(it, one) } }.ifEmpty { break }
            group += more
            left -= more.toSet()
        }
        group.sortWith(compareBy({ ranks.getValue(it) }, { it.name }))
        groups += group.mapIndexed { index, one ->
            StripEntry(one, index > 0 && ranks.getValue(group[index - 1]) < ranks.getValue(one) && group.take(index).any { belong(it, one) })
        }
    }
    return groups
}

/** How far from the network each is used. */
private fun ranks(map: VerticalMap): Map<MapData, Int> {
    val boxes = map.boxes.sortedWith(compareBy({ it.part }, { it.name }))
    val numbers = boxes.withIndex().associate { it.value.name to it.index }
    val columns = columnsOf(boxes.map { it.part }, map.arrows.map { LayoutLink(numbers.getValue(it.from), numbers.getValue(it.to)) })
    return map.data.associateWith { data ->
        data.usedBy.mapNotNull { numbers[it.box] }.minOfOrNull { number ->
            if (boxes[number].part != Part.END) 2 + columns.max() - columns[number] else if (boxes[number].isNetwork) 0 else 1
        } ?: Int.MAX_VALUE
    }
}

/** What a class is about, word for word, without what says where it is used: `Topic` for `NetworkTopic` and `TopicEntity`. */
private fun core(name: String): List<String> {
    val words = Regex("[A-Z]+(?![a-z])|[A-Z]?[a-z0-9]+").findAll(name).map { it.value }.toList()
    return words.dropWhile { it in PLACES }.dropLastWhile { it in PLACES }.ifEmpty { words }
}

private fun List<String>.endsWith(other: List<String>) = size >= other.size && takeLast(other.size) == other

private val PLACES = setOf("Network", "Remote", "Api", "Local", "Cached", "Db", "Database", "Ui", "Domain", "Dto", "DTO", "Entity", "Model", "Response", "Request", "Json", "Row", "Record")
