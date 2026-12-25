package dev.toolbelt.zen

import com.intellij.ide.ui.UISettings
import com.intellij.ui.NewUI

/** The parts of the main window, other than tool windows, that zen mode hides. True means shown. */
internal data class Bars(
    val toolbar: Boolean,
    val navigationBar: Boolean,
    val statusBar: Boolean,
    val buttonStrips: Boolean,
    /** Where the editor tabs are, as in [UISettings.editorTabPlacement]. */
    val tabs: Int,
) {
    /** Changes only what differs between this and [next], so anything else the user has changed since stays that way. */
    fun moveTo(next: Bars) {
        if (next == this) return
        val now = current()
        val ui = UISettings.getInstance()
        if (navigationBar != next.navigationBar) ui.showNavigationBar = next.navigationBar
        if (statusBar != next.statusBar) ui.showStatusBar = next.statusBar
        if (buttonStrips != next.buttonStrips) ui.hideToolStripes = !next.buttonStrips
        // Tabs have more than two places, so they can also be somewhere that is neither this nor next.
        if (tabs != next.tabs && now.tabs == tabs) ui.editorTabPlacement = next.tabs
        if (toolbar != next.toolbar) {
            if (NewUI.isEnabled()) {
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
                toolbar = if (NewUI.isEnabled()) ui.showNewMainToolbar else ui.showMainToolbar,
                navigationBar = ui.showNavigationBar,
                statusBar = ui.showStatusBar,
                buttonStrips = !ui.hideToolStripes,
                tabs = ui.editorTabPlacement,
            )
        }
    }
}
