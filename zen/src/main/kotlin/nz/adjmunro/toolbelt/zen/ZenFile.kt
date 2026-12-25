package nz.adjmunro.toolbelt.zen

import com.intellij.ide.ui.UISettings
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.diagnostic.logger
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.WRITE
import java.util.Properties
import javax.swing.SwingConstants

/**
 * How the window looked before zen mode, on disk for exactly as long as zen mode is on. If the file is there at
 * startup, zen mode was on when the IDE stopped, however it stopped.
 *
 * A file of its own, because the IDE writes its settings when it likes and not in one go. A crash could then
 * leave the hidden toolbar saved and the record of it lost.
 */
internal object ZenFile {
    val path: Path get() = PathManager.getConfigDir().resolve("toolbelt-zen.properties")

    /** Null if zen mode was off. */
    fun read(): Bars? {
        val saved = Properties()
        try {
            Files.newBufferedReader(path).use(saved::load)
        } catch (_: NoSuchFileException) {
            return null
        } catch (e: Exception) {
            // It still says that zen mode was on. What follows treats it as empty.
            logger<ZenMode>().warn("Can't read $path", e)
            saved.clear()
        }
        // Anything missing counts as shown. Too much on screen is easier to put right than too little.
        fun shown(key: String) = saved.getProperty(key) != "false"
        return Bars(
            toolbar = shown(TOOLBAR),
            navigationBar = shown(NAVIGATION_BAR),
            statusBar = shown(STATUS_BAR),
            buttonStrips = shown(BUTTON_STRIPS),
            tabs = saved.getProperty(TABS)?.toIntOrNull() ?: tabsNow(),
        )
    }

    /** Zen mode only changes them if a setting says so, so where they are is the best guess. */
    private fun tabsNow(): Int = UISettings.getInstance().editorTabPlacement.takeIf { it != UISettings.TABS_NONE } ?: SwingConstants.TOP

    /** Returns once the disk has it. */
    fun write(bars: Bars) {
        val saved = Properties()
        saved.setProperty(TOOLBAR, bars.toolbar.toString())
        saved.setProperty(NAVIGATION_BAR, bars.navigationBar.toString())
        saved.setProperty(STATUS_BAR, bars.statusBar.toString())
        saved.setProperty(BUTTON_STRIPS, bars.buttonStrips.toString())
        saved.setProperty(TABS, bars.tabs.toString())
        val half = path.resolveSibling("${path.fileName}.tmp")
        Files.newBufferedWriter(half).use { saved.store(it, "What Toolbelt's zen mode hid. Deleted when you leave it.") }
        FileChannel.open(half, WRITE).use { it.force(true) }
        Files.move(half, path, ATOMIC_MOVE, REPLACE_EXISTING)
    }

    fun delete() {
        Files.deleteIfExists(path)
    }

    private const val TOOLBAR = "toolbar"
    private const val NAVIGATION_BAR = "navigationBar"
    private const val STATUS_BAR = "statusBar"
    private const val BUTTON_STRIPS = "buttonStrips"
    private const val TABS = "editorTabPlacement"
}
