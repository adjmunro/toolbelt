package nz.adjmunro.toolbelt.canvas

import com.intellij.ui.SpeedSearchBase

/** Type to jump to an item, with the IDE's own box for what you typed. */
class CanvasSpeedSearch private constructor(canvas: ItemCanvas<*, *>) : SpeedSearchBase<ItemCanvas<*, *>>(canvas, null) {
    override fun getSelectedIndex(): Int = myComponent.run { searchable.indexOfFirst { it.key == selected } }

    override fun getElementCount(): Int = myComponent.searchable.size

    override fun getElementAt(viewIndex: Int): Any = myComponent.searchable[viewIndex]

    override fun getElementText(element: Any?): String? = (element as? Named)?.text

    override fun selectElement(element: Any?, selectedText: String?) {
        (element as? Named)?.let(myComponent::jumpTo)
    }

    companion object {
        fun install(canvas: ItemCanvas<*, *>): CanvasSpeedSearch = CanvasSpeedSearch(canvas).apply { setupListeners() }
    }
}
