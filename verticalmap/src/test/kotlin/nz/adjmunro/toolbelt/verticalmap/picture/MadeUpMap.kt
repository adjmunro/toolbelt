package nz.adjmunro.toolbelt.verticalmap.picture

import com.intellij.psi.SmartPsiElementPointer
import nz.adjmunro.toolbelt.verticalmap.CodeLink
import nz.adjmunro.toolbelt.verticalmap.CodePointer
import nz.adjmunro.toolbelt.verticalmap.MapArrow
import nz.adjmunro.toolbelt.verticalmap.MapBox
import nz.adjmunro.toolbelt.verticalmap.MapCall
import nz.adjmunro.toolbelt.verticalmap.MapData
import nz.adjmunro.toolbelt.verticalmap.MapFunction
import nz.adjmunro.toolbelt.verticalmap.MapNote
import nz.adjmunro.toolbelt.verticalmap.MapSpot
import nz.adjmunro.toolbelt.verticalmap.Part
import nz.adjmunro.toolbelt.verticalmap.VerticalMap
import java.lang.reflect.Proxy

/** Leads nowhere, for tests that open nothing. */
@Suppress("UNCHECKED_CAST")
internal val NO_CODE: CodePointer = Proxy.newProxyInstance(MapSpot::class.java.classLoader, arrayOf(SmartPsiElementPointer::class.java)) { self, method, arguments ->
    when (method.name) {
        "equals" -> self === arguments[0]
        "hashCode" -> 1
        "toString" -> "no code"
        else -> null
    }
} as CodePointer

/**
 * A map without any code behind it. There is a line for each box with its part and its functions, and one for each call:
 *
 * ```
 * ui BookScreen
 * vm BookViewModel : state, refresh
 * end* BookDao : getAll
 * BookScreen > BookViewModel.state
 * BookViewModel.refresh ~> BookDao.getAll
 * data Book : BookViewModel.state
 * ```
 *
 * The box with a star is where the map starts, or `end BookDao : getAll*` for a function. A `~` before a name in `middle`
 * says that ViewModels ask for it.
 */
internal fun madeUpMap(text: String, change: (MapBox) -> MapBox = { it }): VerticalMap {
    val lines = text.trimIndent().lines().map { it.trim() }.filter { it.isNotEmpty() }
    val starts = ArrayList<MapSpot>()
    val parts = mapOf("ui" to Part.UI, "vm" to Part.VIEW_MODEL, "middle" to Part.MIDDLE, "end" to Part.END, "net" to Part.END)
    val boxes = lines.mapNotNull { line ->
        val word = line.substringBefore(' ')
        val part = parts[word.removeSuffix("*")] ?: return@mapNotNull null
        val name = line.substringAfter(' ').trim().substringBefore(" :").trim()
        val functions = line.substringAfter(" : ", "").split(", ").filter { it.isNotEmpty() }
        val box = name.removePrefix("~")
        if (word.endsWith("*")) starts += MapSpot(box, null)
        functions.filter { it.endsWith("*") }.mapTo(starts) { MapSpot(box, it.removeSuffix("*")) }
        change(
            MapBox(
                box, part, isNetwork = word.startsWith("net"), isAskedByViewModels = name != box, interfaces = emptyList(),
                functions = functions.map { MapFunction(it.removeSuffix("*"), listOf(NO_CODE)) }, labels = emptyList(), passedOnBy = emptyList(), openedBy = emptyList(), notes = emptyList(), code = listOf(NO_CODE),
            ),
        )
    }
    val names = boxes.map { it.name }.toSet()
    fun spot(name: String) = if (name in names) MapSpot(name, null) else MapSpot(name.substringBeforeLast('.'), name.substringAfterLast('.')).also { require(it.box in names) { name } }
    val calls = lines.filter { " > " in it || " ~> " in it }.map { line ->
        val isDashed = " ~> " in line
        val (from, to) = line.split(if (isDashed) " ~> " else " > ")
        MapCall(spot(from), spot(to)) to isDashed
    }
    val arrows = calls.filter { (call, _) -> call.from.box != call.to.box }.groupBy({ (call, _) -> call.from.box to call.to.box }, { it.second })
        .map { (ends, dashed) -> MapArrow(ends.first, ends.second, dashed.all { it }) }
    val data = lines.filter { it.startsWith("data ") }.map { line ->
        MapData(line.removePrefix("data ").substringBefore(" : "), NO_CODE, line.substringAfter(" : ", "").split(", ").filter { it.isNotEmpty() }.map(::spot))
    }
    return VerticalMap(starts.firstOrNull()?.box.orEmpty(), boxes, arrows, data, calls.map { it.first }, starts, leadsNowhere = false)
}

internal fun link(name: String) = CodeLink(name, NO_CODE)

internal fun usedThrough(type: String): MapNote = MapNote.UsedThrough(type)

/** A map with [count] boxes and [rows] functions, all of them linked. */
internal fun bigMap(count: Int, rows: Int): VerticalMap {
    val parts = List(count) { if (it < count / 6) "ui" else if (it < count / 3) "vm" else if (it < count * 5 / 6) "middle" else "end" }
    val each = rows / count
    fun name(box: Int) = "${parts[box]}Class$box"
    return madeUpMap(
        buildString {
            for (box in 0 until count) appendLine("${parts[box]}${if (box == count / 2) "*" else ""} ${name(box)} : ${(0 until each).joinToString { "function$it" }}")
            for (box in 1 until count) for (caller in setOf(box / 2, box * 2 / 3)) if (caller < box) for (row in 0 until each) appendLine("${name(caller)}.function$row > ${name(box)}.function${(row + box) % each}")
        },
    )
}
