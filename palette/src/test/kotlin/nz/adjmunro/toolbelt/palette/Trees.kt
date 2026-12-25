package nz.adjmunro.toolbelt.palette

// A short way to write trees and palettes in tests: "a", "(a | b)", "(a / (b | c))", and "~a" for a hidden one.

internal fun Node?.text(): String = when {
    this == null -> "-"
    isCell -> if (visible) id else "~$id"
    else -> "(${parts[0].text()} ${if (down) "/" else "|"} ${parts[1].text()})"
}

internal fun tree(text: String): Node? = if (text == "-") null else Reader(text).read()

private class Reader(private val text: String) {
    private var at = 0

    fun read(): Node {
        if (text[at] != '(') {
            val hidden = text[at] == '~'
            if (hidden) at++
            val start = at
            while (at < text.length && text[at] !in " )") at++
            return Node(text.substring(start, at), visible = !hidden)
        }
        at++
        val first = read()
        val down = text[at + 1] == '/'
        at += 3
        val second = read()
        at++
        return split(first, second, down)
    }
}

/** Each palette's tabs, the front one marked with a star, such as "[*a, (b | c)]". Closed ones begin with "closed". */
internal fun PaletteState.text(): String = palettes.joinToString(" ") { palette ->
    (if (palette.open) "" else "closed ") + palette.tabs.withIndex().joinToString(", ", "[", "]") { (i, tab) -> (if (i == palette.selected) "*" else "") + tab.root.text() }
}

/** One open palette for each list, with tab IDs counting up from 1. The last one is the one used last. */
internal fun palettes(vararg palettes: List<String>): PaletteState {
    var tab = 0
    return PaletteState(palettes.mapIndexed { i, tabs ->
        Palette(
            i + 1, used = i + 1, selected = maxOf(0, tabs.indexOfFirst { it.startsWith("*") }),
            tabs = tabs.map { PaletteTab(++tab, root = tree(it.removePrefix("*"))) },
        )
    })
}
