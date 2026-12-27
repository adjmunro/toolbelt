package nz.adjmunro.toolbelt.verticalmap

/** What Back and Forward go through, at most [most] of them. */
internal class MapHistory<T : Any>(private val most: Int) {
    private val entries = ArrayList<T>()
    private var place = -1

    /** The one that is shown. */
    val current: T? get() = entries.getOrNull(place)

    fun canGo(steps: Int): Boolean = place + steps in entries.indices

    fun go(steps: Int) {
        if (canGo(steps)) place += steps
    }

    /** Comes after the current one. Whatever was ahead of that is gone. */
    fun add(new: T) {
        while (entries.size > place + 1) entries.removeLast()
        entries += new
        if (entries.size > most) entries.removeFirst()
        place = entries.lastIndex
    }

    fun replaceCurrent(new: T) {
        if (place >= 0) entries[place] = new
    }

    fun clear() {
        entries.clear()
        place = -1
    }
}
