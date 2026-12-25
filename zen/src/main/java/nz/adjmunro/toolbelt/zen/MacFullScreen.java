package nz.adjmunro.toolbelt.zen;

import com.intellij.openapi.util.SystemInfoRt;
import com.intellij.ui.mac.MacFullScreenControlsManager;

/**
 * Internal API: in full screen, macOS keeps room for the window buttons in the main toolbar. Without this call
 * they stay on top of the editor when the toolbar goes. "Toolbar" in the View menu does the same, and there is
 * no public way. In Java because the class is internal to its Kotlin module.
 */
final class MacFullScreen {
    private MacFullScreen() {}

    static void toolbarChanged(boolean shown) {
        if (SystemInfoRt.isMac) MacFullScreenControlsManager.INSTANCE.updateForNewMainToolbar(shown);
    }
}
