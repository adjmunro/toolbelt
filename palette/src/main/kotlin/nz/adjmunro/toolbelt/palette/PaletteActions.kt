package nz.adjmunro.toolbelt.palette

import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.PlatformDataKeys
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowManager

/** What an action can work with, or null where there is nothing for it to do. */
private fun palettes(e: AnActionEvent): Palettes? =
    e.project?.takeIf { !it.isDefault && PaletteFeature.isEnabled }?.let(Palettes::getInstance)?.takeIf { it.isActive }

internal class NewPaletteAction : DumbAwareAction() {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible = palettes(e) != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        palettes(e)?.open()
    }
}

/** One entry for each palette, to bring it to the front or open it again. */
internal class PaletteListGroup : ActionGroup(), DumbAware {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

    override fun getChildren(e: AnActionEvent?): Array<AnAction> {
        val palettes = e?.let(::palettes) ?: return EMPTY_ARRAY
        return palettes.state.palettes.sortedByDescending { it.used }.map { Entry(it, palettes) }.toTypedArray()
    }

    private class Entry(private val palette: Palette, palettes: Palettes) : DumbAwareAction() {
        init {
            val names = palette.tabs.flatMap { tab -> if (tab.name.isEmpty()) tab.root.cells.map { palettes.title(it.id) } else listOf(tab.name) }
            templatePresentation.setText((if (palette.open) "" else "Reopen ") + names.distinct().joinToString(", ").ifEmpty { "Empty Palette" }, false)
        }

        override fun actionPerformed(e: AnActionEvent) {
            palettes(e)?.reopen(palette.id)
        }
    }
}

/** Works on the front tab of the palette that has the focus, or that was used last. */
internal abstract class TabAction : DumbAwareAction() {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

    final override fun update(e: AnActionEvent) {
        val palettes = palettes(e)
        val palette = palettes?.current
        e.presentation.isVisible = palettes != null
        e.presentation.isEnabled = palette?.front != null && canDo(palette)
    }

    final override fun actionPerformed(e: AnActionEvent) {
        val palettes = palettes(e) ?: return
        val palette = palettes.current ?: return
        perform(palettes, palette, (palette.front ?: return).id)
    }

    protected open fun canDo(palette: Palette): Boolean = true
    protected abstract fun perform(palettes: Palettes, palette: Palette, tab: Int)
}

internal class NewTabAction : TabAction() {
    override fun perform(palettes: Palettes, palette: Palette, tab: Int) = palettes.addTab(palette.id)
}

internal class RenameTabAction : TabAction() {
    override fun perform(palettes: Palettes, palette: Palette, tab: Int) = palettes.rename(tab)
}

internal class CloseTabAction : TabAction() {
    override fun perform(palettes: Palettes, palette: Palette, tab: Int) = palettes.closeTab(tab)
}

internal class ClosePaletteAction : TabAction() {
    override fun perform(palettes: Palettes, palette: Palette, tab: Int) = palettes.close(palette.id)
}

internal abstract class MoveTabAction(private val step: Int) : TabAction() {
    override fun canDo(palette: Palette): Boolean = palette.selected + step in palette.tabs.indices
    override fun perform(palettes: Palettes, palette: Palette, tab: Int) = palettes.moveTab(tab, step)
}

internal class MoveTabRightAction : MoveTabAction(1)
internal class MoveTabLeftAction : MoveTabAction(-1)

internal abstract class SelectTabAction(private val step: Int) : TabAction() {
    override fun canDo(palette: Palette): Boolean = palette.tabs.size > 1
    override fun perform(palettes: Palettes, palette: Palette, tab: Int) = palettes.selectNext(step)
}

internal class NextTabAction : SelectTabAction(1)
internal class PreviousTabAction : SelectTabAction(-1)

internal abstract class ToolWindowAction(private val inPalette: Boolean) : DumbAwareAction() {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

    final override fun update(e: AnActionEvent) {
        val toolWindow = toolWindow(e)
        e.presentation.isEnabledAndVisible = toolWindow != null && palettes(e)?.isInPalette(toolWindow.id) == inPalette
    }

    final override fun actionPerformed(e: AnActionEvent) {
        perform(palettes(e) ?: return, (toolWindow(e) ?: return).id)
    }

    /** The one whose menu this is, or else the one with the focus. */
    private fun toolWindow(e: AnActionEvent): ToolWindow? {
        e.getData(PlatformDataKeys.TOOL_WINDOW)?.let { return it }
        val manager = ToolWindowManager.getInstance(e.project ?: return null)
        return manager.activeToolWindowId?.let(manager::getToolWindow)
    }

    protected abstract fun perform(palettes: Palettes, toolWindow: String)
}

internal class MoveInAction : ToolWindowAction(inPalette = false) {
    override fun perform(palettes: Palettes, toolWindow: String) = palettes.moveIn(toolWindow)
}

internal class MoveOutAction : ToolWindowAction(inPalette = true) {
    override fun perform(palettes: Palettes, toolWindow: String) = palettes.moveOut(toolWindow)
}
