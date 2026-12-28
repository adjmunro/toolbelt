package nz.adjmunro.toolbelt.zen

import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionWrapper

/**
 * The little that zen mode has to know about IdeaVim. By name, because most people don't have it and none of it is
 * promised to stay. If it changes, Esc in IdeaVim just doesn't count.
 */
internal object IdeaVim {
    /** Whether [action] is the one that gives Vim keys such as Esc. */
    fun takesKeysWith(action: AnAction): Boolean = unwrapped(action).javaClass.name == "$PACKAGE.action.VimShortcutKeyAction"

    /**
     * Whether no mapping, and no command such as `gg`, is half typed. Esc cancels one and then goes on to the IDE as if
     * it hadn't. Anything else that Vim cancels keeps the key from the IDE.
     */
    fun isIdle(action: AnAction): Boolean = try {
        val handler = Class.forName("$PACKAGE.KeyHandler", true, unwrapped(action).javaClass.classLoader)
        val state = handler.getMethod("getInstance").invoke(null)["getKeyHandlerState"]
        state["getMappingState"]["getHasKeys"] == false && state["getCommandBuilder"]["isBuildingMultiKeyCommand"] == false
    } catch (_: ReflectiveOperationException) {
        false
    } catch (_: LinkageError) {
        false
    }

    private operator fun Any?.get(getter: String): Any? = this?.javaClass?.getMethod(getter)?.invoke(this)

    private fun unwrapped(action: AnAction): AnAction = (action as? AnActionWrapper)?.delegate ?: action

    private const val PACKAGE = "com.maddyhome.idea.vim"
}
