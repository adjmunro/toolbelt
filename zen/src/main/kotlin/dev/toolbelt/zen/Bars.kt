package dev.toolbelt.zen

import com.intellij.ide.ui.UISettings
import com.intellij.ui.ExperimentalUI

/** The parts of the main window, other than tool windows, that zen mode hides. True means shown. */
internal data class Bars(
    val toolbar: Boolean,
    val navigationBar: Boolean,
    val statusBar: Boolean,
    val buttonStrips: Boolean,
    /** Where the editor tabs are, as in [UISettings.editorTabPlacement]. */
    val tabs: Int,
) {
    /**
     * Changes what differs between this and [next]. A part that no longer looks the way this says was changed by
     * the user in the meantime, so it stays as they left it.
     */
    fun moveTo(next: Bars) {
        if (next == this) return
        val now = current()
        val ui = UISettings.getInstance()
        if (navigationBar != next.navigationBar && now.navigationBar == navigationBar) ui.showNavigationBar = next.navigationBar
        if (statusBar != next.statusBar && now.statusBar == statusBar) ui.showStatusBar = next.statusBar
        if (buttonStrips != next.buttonStrips && now.buttonStrips == buttonStrips) ui.hideToolStripes = !next.buttonStrips
        if (tabs != next.tabs && now.tabs == tabs) ui.editorTabPlacement = next.tabs
        if (toolbar != next.toolbar && now.toolbar == toolbar) {
            if (ExperimentalUI.isNewUI()) {
                ui.showNewMainToolbar = next.toolbar
                MacFullScreen.toolbarChanged(next.toolbar)
            } else {
                ui.showMainToolbar = next.toolbar
            }
        }
        if (current() != now) ui.fireUISettingsChanged()
    }

    companion object {
        fun current(): Bars {
            val ui = UISettings.getInstance()
            return Bars(
                // The new UI has a setting of its own for this, as "Toolbar" in the View menu does.
                toolbar = if (ExperimentalUI.isNewUI()) ui.showNewMainToolbar else ui.showMainToolbar,
                navigationBar = ui.showNavigationBar,
                statusBar = ui.showStatusBar,
                buttonStrips = !ui.hideToolStripes,
                tabs = ui.editorTabPlacement,
            )
        }
    }
}
