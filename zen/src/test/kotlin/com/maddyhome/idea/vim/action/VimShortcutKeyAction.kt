package com.maddyhome.idea.vim.action

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.DumbAwareAction
import com.maddyhome.idea.vim.KeyHandler
import com.maddyhome.idea.vim.api.injector
import com.maddyhome.idea.vim.state.mode.Mode

/**
 * Takes Esc as IdeaVim 2.50 was seen to: always, and it runs the IDE's own Esc only in normal mode with nothing
 * pending. A half-typed mapping or command is the exception, which it drops before it does the same.
 */
class VimShortcutKeyAction(private val editor: Editor) : DumbAwareAction() {
    /** An operator, a count or a register. Esc cancels it. */
    var isBusy = false

    /** Esc goes back to plain normal mode from any other. */
    var mode: Mode
        get() = injector.vimState.mode
        set(value) {
            injector.vimState.mode = value
        }

    /** As `inoremap <Esc> <Esc><Esc>`, so the same press goes on to the IDE's own Esc. */
    var isEscDoubled = false
    var onLeaving: () -> Unit = {}

    /** One made with the mouse when Vim leaves the mouse alone. */
    var hasOwnSelection = false
    var isEnabled = true
    var onUpdate: (DataContext) -> Unit = {}
    private val state = KeyHandler.getInstance().keyHandlerState
    val mapping = state.mappingState
    val command = state.commandBuilder

    init {
        mode = Mode.NORMAL()
    }

    override fun update(e: AnActionEvent) {
        onUpdate(e.dataContext)
        e.presentation.isEnabled = isEnabled
    }

    override fun getActionUpdateThread() = ActionUpdateThread.EDT

    override fun actionPerformed(e: AnActionEvent) {
        if (hasOwnSelection) editor.selectionModel.removeSelection()
        hasOwnSelection = false
        val normal = mode as? Mode.NORMAL
        if (isBusy || normal == null || normal.isInsertPending || normal.isReplacePending) {
            isBusy = false
            mode = Mode.NORMAL()
            onLeaving()
            if (!isEscDoubled) return
        }
        mapping.hasKeys = false
        command.isHalfTyped = false
        val actions = ActionManager.getInstance()
        actions.tryToExecute(actions.getAction(IdeActions.ACTION_EDITOR_ESCAPE), null, editor.contentComponent, "IdeaVim", true)
            .waitFor(5_000)
    }
}
