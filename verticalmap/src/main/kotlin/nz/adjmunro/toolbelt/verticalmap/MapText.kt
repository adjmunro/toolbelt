package nz.adjmunro.toolbelt.verticalmap

/** The map as text. Everything is sorted, so that two maps can be compared line by line. */
fun VerticalMap.asText(): String = buildString {
    appendLine("start: $start")
    section("boxes", boxes.sortedWith(compareBy({ it.part }, { it.name })).map { it.line() })
    section("arrows", arrows.map { "${it.from} ${if (it.isDashed) "~>" else "->"} ${it.to}" }.sorted())
    section("labels", boxes.flatMap { box -> box.labels.map { "${box.name} : ${it.name}" } }.sorted())
    section("opened by", boxes.flatMap { box -> box.openedBy.map { "${box.name} : ${it.name}" } }.sorted())
    section("data", data.map { it.name }.sorted())
    section("notes", boxes.flatMap { box -> box.notes.map { "${box.name} : ${it.text()}" } }.sorted())
}

private fun StringBuilder.section(title: String, lines: List<String>) {
    if (lines.isEmpty()) return
    appendLine().appendLine(title)
    lines.distinct().forEach(::appendLine)
}

private fun MapBox.line(): String {
    val part = when (part) {
        Part.UI -> "ui"
        Part.VIEW_MODEL -> "vm"
        Part.MIDDLE -> "middle"
        Part.END -> "end"
    }
    val shared = if (interfaces.isEmpty()) "" else interfaces.sorted().joinToString(prefix = " (", postfix = ")")
    val members = if (functions.isEmpty()) "" else functions.map { it.name }.sorted().joinToString(prefix = " : ")
    return part.padEnd(8) + name + shared + members
}

private fun MapNote.text(): String = when (this) {
    is MapNote.UsedThrough -> "Used through $type"
    MapNote.MoreUses -> "More uses"
}
