package nz.adjmunro.toolbelt.modulemap

import com.intellij.ui.SpeedSearchBase

/** Type to jump to a module, with the IDE's own box for what you typed. */
internal class MapSpeedSearch private constructor(canvas: MapCanvas) : SpeedSearchBase<MapCanvas>(canvas, null) {
    override fun getSelectedIndex(): Int = myComponent.run { drawing.indexOf(selected) ?: -1 }

    override fun getElementCount(): Int = myComponent.drawing.modules.size

    override fun getElementAt(viewIndex: Int): Any = myComponent.drawing.modules[viewIndex]

    override fun getElementText(element: Any?): String? = (element as? DrawnModule)?.module?.label

    override fun selectElement(element: Any?, selectedText: String?) {
        val index = myComponent.drawing.indexOf((element as? DrawnModule)?.module?.key) ?: return
        myComponent.select(index, isScrolling = true)
    }

    companion object {
        fun install(canvas: MapCanvas): MapSpeedSearch = MapSpeedSearch(canvas).apply { setupListeners() }
    }
}
