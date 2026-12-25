package nz.adjmunro.toolbelt.bongocat

import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.ex.AnActionListener

/**
 * The only place that hears typing. The platform insists on handing over the character, and nothing here
 * may read it: from this point on the cat knows that a key was typed and in which editor, never which key.
 * TypedCharacterTest checks the compiled code for that.
 */
internal class BongoCatTypingListener : AnActionListener {
    @Suppress("UNUSED_PARAMETER")
    override fun afterEditorTyping(c: Char, dataContext: DataContext) {
        if (!BongoCatFeature.isEnabled) return
        BongoCats.getInstance().keyTyped(CommonDataKeys.EDITOR.getData(dataContext) ?: return)
    }
}
