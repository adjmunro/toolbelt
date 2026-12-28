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
     * Whether Vim is in plain normal mode, with no mapping and no command such as `gg` half typed. Ask before Vim acts.
     * Esc drops something half typed and goes on to the IDE as if it hadn't, and a mapping can send it on from any mode.
     */
    fun isIdle(action: AnAction): Boolean = try {
        val loader = unwrapped(action).javaClass.classLoader
        val handler = Class.forName("$PACKAGE.KeyHandler", true, loader)
        val state = handler.getMethod("getInstance").invoke(null)["getKeyHandlerState"]
        state["getMappingState"]["getHasKeys"] == false && state["getCommandBuilder"]["isBuildingMultiKeyCommand"] == false &&
            isNormalMode(loader)
    } catch (_: ReflectiveOperationException) {
        false
    } catch (_: LinkageError) {
        false
    }

    /** After Ctrl-O it is normal mode too, with a return to insert or replace pending, which Esc calls off. */
    private fun isNormalMode(loader: ClassLoader?): Boolean {
        val injector = Class.forName("$PACKAGE.api.VimInjectorKt", true, loader).getMethod("getInjector").invoke(null)
        val mode = injector["getVimState"]["getMode"] ?: return false
        return mode.javaClass.name == "$PACKAGE.state.mode.Mode\$NORMAL" &&
            mode.javaClass.methods.none { it.name in PENDING && it.invoke(mode) == true }
    }

    private operator fun Any?.get(getter: String): Any? = this?.javaClass?.getMethod(getter)?.invoke(this)

    private fun unwrapped(action: AnAction): AnAction = (action as? AnActionWrapper)?.delegate ?: action

    private const val PACKAGE = "com.maddyhome.idea.vim"
    private val PENDING = setOf("isInsertPending", "isReplacePending")
}
