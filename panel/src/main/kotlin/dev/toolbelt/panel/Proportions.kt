package dev.toolbelt.panel

import com.intellij.openapi.ui.NullableComponent
import com.intellij.openapi.ui.Splitter
import com.intellij.openapi.ui.ThreeComponentsSplitter
import java.awt.Component
import javax.swing.JComponent
import kotlin.math.abs

/**
 * Reads and sets how the window is divided. [centre] is the component that would be the editor in another window. The
 * IDE puts it in two nested splitters, one with the left and right side and one with the bottom.
 *
 * The weights in the IDE's layout won't do. With no editor in the middle, it doesn't update them for left and right, and
 * it changes them when a tool window is activated, without changing its size.
 */
internal class Proportions(private val centre: JComponent) {
    private val splitters: List<ThreeComponentsSplitter>
        get() = generateSequence<Component>(centre.parent) { it.parent }.takeWhile { it is ThreeComponentsSplitter }
            .map { it as ThreeComponentsSplitter }.toList()

    /** Changes when a side shows something else or the window gets another size. Then the shares have to be set again. */
    fun shape(): Any {
        val all = splitters
        // Not the size of the inner splitter. That changes when the user drags the divider of the outer one.
        val outer = all.lastOrNull()
        return listOf(outer?.width, outer?.height) + all.flatMap { it.sides() }.flatMap { (_, component) ->
            if (component is Splitter) listOf(component.firstComponent, component.secondComponent) else listOf(component)
        }.map(System::identityHashCode)
    }

    fun set(shares: Shares) {
        for (splitter in splitters) {
            val (first, last) = splitter.sides()
            val middle = splitter.innerComponent.isThere()
            // With nothing in the middle, the last side gets what the first one leaves. The IDE won't let you drag the
            // divider past the size it has for the last side though, so that has to be small.
            val whole = if (middle) 1f else shares.of(first.first) + shares.of(last.first)
            if (first.second.isThere()) splitter.firstSize = (splitter.length * shares.of(first.first) / whole).toInt()
            if (last.second.isThere()) splitter.lastSize = if (middle) (splitter.length * shares.of(last.first)).toInt() else 1
            for ((side, component) in splitter.sides()) (component as? Splitter)?.proportion = shares.splitOf(side)
        }
        splitters.lastOrNull()?.validate()
    }

    /** [old] for whatever can't be seen at the moment, or has hardly moved. */
    fun read(old: Shares): Shares {
        var shares = old
        for (splitter in splitters) {
            if (splitter.length <= 0) continue
            val there = splitter.sides().filter { (_, component) -> component.isThere() }
            // A side that has the window to itself says nothing about its share.
            if (there.size + (if (splitter.innerComponent.isThere()) 1 else 0) > 1) {
                val read = there.associate { (side, component) -> side to splitter.lengthOf(component!!).toFloat() / splitter.length }
                val whole = if (splitter.innerComponent.isThere()) 1f else there.map { old.of(it.first) }.sum()
                val moved = read.any { (side, share) -> abs(share - old.of(side) / whole) * splitter.length >= 2 }
                if (moved) read.forEach { (side, share) -> shares = shares.with(side, share) }
            }
            for ((side, component) in there) {
                val share = (component as? Splitter)?.proportion ?: continue
                if (abs(share - old.splitOf(side)) >= 0.005f) shares = shares.withSplit(side, share)
            }
        }
        return shares
    }

    private val ThreeComponentsSplitter.length get() = if (orientation) height else width

    private fun ThreeComponentsSplitter.lengthOf(component: Component) = if (orientation) component.height else component.width

    private fun ThreeComponentsSplitter.sides(): List<Pair<Side, JComponent?>> =
        if (orientation) listOf(Side.TOP to firstComponent, Side.BOTTOM to lastComponent)
        else listOf(Side.LEFT to firstComponent, Side.RIGHT to lastComponent)

    private fun JComponent?.isThere(): Boolean = this != null && isVisible && !NullableComponent.Check.isNull(this)
}
