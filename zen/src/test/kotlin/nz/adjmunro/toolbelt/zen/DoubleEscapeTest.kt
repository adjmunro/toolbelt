package nz.adjmunro.toolbelt.zen

import com.intellij.codeInsight.daemon.impl.IntentionsUI
import com.intellij.codeInsight.daemon.impl.IntentionsUIImpl
import com.intellij.codeInsight.highlighting.HighlightManager
import com.intellij.codeInsight.inline.completion.InlineCompletion
import com.intellij.codeInsight.inline.completion.InlineCompletionEvent
import com.intellij.codeInsight.inline.completion.InlineCompletionProvider
import com.intellij.codeInsight.inline.completion.InlineCompletionProviderID
import com.intellij.codeInsight.inline.completion.InlineCompletionRequest
import com.intellij.codeInsight.inline.completion.elements.InlineCompletionGrayTextElement
import com.intellij.codeInsight.inline.completion.session.InlineCompletionContext
import com.intellij.codeInsight.inline.completion.suggestion.InlineCompletionSingleSuggestion
import com.intellij.codeInsight.template.TemplateManager
import com.intellij.codeInsight.template.impl.ConstantNode
import com.intellij.codeInsight.template.impl.TemplateManagerImpl
import com.intellij.find.EditorSearchSession
import com.intellij.ide.IdeEventQueue
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.editor.Caret
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.editor.actionSystem.EditorActionHandler
import com.intellij.openapi.editor.actionSystem.EditorActionHandlerBean
import com.intellij.openapi.editor.colors.EditorColors
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.extensions.LoadingOrder
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.ui.popup.IdePopupEventDispatcher
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.ToolWindowAnchor.BOTTOM
import com.intellij.testFramework.replaceService
import java.awt.AWTEvent
import java.awt.Component
import java.awt.DefaultKeyboardFocusManager
import java.awt.KeyboardFocusManager
import java.awt.Window
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import java.util.stream.Stream
import javax.swing.JDialog
import javax.swing.JPanel
import javax.swing.JPopupMenu
import javax.swing.MenuSelectionManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flowOf

/** Which presses of Esc count. The IDE's own handling of Esc runs for real, in an editor that thinks it has the focus. */
class DoubleEscapeTest : ZenTestCase() {
    private lateinit var editor: Editor

    /** Nothing here is on screen, so nothing can have the real focus. */
    private var focusOwner: Component? = null
    private var focusedWindow: Window? = null

    override fun setUp() {
        super.setUp()
        myFixture.configureByText("a.txt", "completion compliment com<caret>")
        editor = myFixture.editor
        focusOwner = editor.contentComponent
        val real = KeyboardFocusManager.getCurrentKeyboardFocusManager()
        KeyboardFocusManager.setCurrentKeyboardFocusManager(object : DefaultKeyboardFocusManager() {
            override fun getFocusOwner(): Component? = this@DoubleEscapeTest.focusOwner
            override fun getFocusedWindow(): Window? = this@DoubleEscapeTest.focusedWindow
        })
        Disposer.register(testRootDisposable) { KeyboardFocusManager.setCurrentKeyboardFocusManager(real) }
        enter()
    }

    fun `test twice in the editor counts, once doesn't, and neither is taken from the IDE`() {
        assertFalse(escape().isConsumed)
        assertFalse(zen.isRevealed)

        assertFalse(escape().isConsumed)
        assertTrue(zen.isRevealed)

        escape()
        assertTrue("a third is the first of the next pair", zen.isRevealed)
        escape()
        assertFalse(zen.isRevealed)
    }

    fun `test two slow ones don't count`() {
        escape()
        wait(350)
        escape()
        assertFalse(zen.isRevealed)

        pause()
        escape()
        wait(200)
        escape()
        assertTrue("a leisurely pair is fine", zen.isRevealed)
    }

    fun `test another key or a click in between`() {
        escape()
        key(KeyEvent.KEY_PRESSED, KeyEvent.VK_A, 'a')
        key(KeyEvent.KEY_RELEASED, KeyEvent.VK_A, 'a')
        escape()
        assertFalse(zen.isRevealed)

        pause()
        escape()
        send(MouseEvent(JPanel(), MouseEvent.MOUSE_PRESSED, 0, InputEvent.BUTTON1_DOWN_MASK, 1, 1, 1, false, MouseEvent.BUTTON1))
        escape()
        assertFalse(zen.isRevealed)
    }

    fun `test holding the key down`() {
        repeat(9) {
            key(KeyEvent.KEY_PRESSED, KeyEvent.VK_ESCAPE, ESC)
            assertFalse(zen.isRevealed)
        }
        key(KeyEvent.KEY_RELEASED, KeyEvent.VK_ESCAPE, ESC)

        pause()
        escape()
        repeat(9) {
            key(KeyEvent.KEY_PRESSED, KeyEvent.VK_ESCAPE, ESC)
            assertTrue("a tap and then a hold is one pair", zen.isRevealed)
        }
        key(KeyEvent.KEY_RELEASED, KeyEvent.VK_ESCAPE, ESC)
    }

    fun `test shift Esc is another shortcut`() {
        escape(InputEvent.SHIFT_DOWN_MASK)
        escape(InputEvent.SHIFT_DOWN_MASK)
        assertFalse(zen.isRevealed)
    }

    fun `test one that clears the selection`() {
        editor.selectionModel.setSelection(0, 5)

        escape()
        assertFalse("Esc still does its job", editor.selectionModel.hasSelection())
        escape()
        assertFalse(zen.isRevealed)
        escape()
        assertTrue("the two after it count", zen.isRevealed)
    }

    fun `test one that goes back to a single caret`() {
        editor.caretModel.addCaret(editor.offsetToVisualPosition(0), false)

        escape()
        assertEquals("Esc still does its job", 1, editor.caretModel.caretCount)
        escape()
        assertFalse(zen.isRevealed)
        escape()
        assertTrue("the two after it count", zen.isRevealed)
    }

    /** A real bulb needs a window on screen. This one does the same: Esc is on while it shows, and does nothing. */
    private fun useLightBulb() {
        project.replaceService(IntentionsUI::class.java, object : IntentionsUIImpl(project) {
            override fun hide() {
                LightBulb.isShowing = false
            }
        }, testRootDisposable)
        val bean = EditorActionHandlerBean()
        bean.action = IdeActions.ACTION_EDITOR_ESCAPE
        bean.implementationClass = LightBulb::class.java.name
        bean.setPluginDescriptor(PluginManagerCore.getPlugin(PluginId.getId("nz.adjmunro.toolbelt"))!!)
        ExtensionPointName<EditorActionHandlerBean>("com.intellij.editorActionHandler").point
            .registerExtension(bean, LoadingOrder.LAST, testRootDisposable)
        LightBulb.isShowing = true
    }

    fun `test one that only hides a light bulb counts`() {
        useLightBulb()
        assertTrue(escape().isConsumed)
        escape()
        assertTrue(zen.isRevealed)

        pause()
        LightBulb.isShowing = true
        editor.selectionModel.setSelection(0, 5)
        escape()
        escape()
        assertTrue("but clearing a selection is still a job", zen.isRevealed)
    }

    class LightBulb(private val next: EditorActionHandler) : EditorActionHandler() {
        override fun doExecute(editor: Editor, caret: Caret?, dataContext: DataContext?) = next.execute(editor, caret, dataContext)

        override fun isEnabledForCaret(editor: Editor, caret: Caret, dataContext: DataContext?) =
            isShowing || next.isEnabled(editor, caret, dataContext)

        companion object {
            var isShowing = false
        }
    }

    /** The bulb matters. With one, the IDE hides the suggestion and then passes the key on, as if it hadn't used it. */
    fun `test one that dismisses a grey suggestion, with a light bulb next to it`() {
        InlineCompletionProvider.EP_NAME.point.registerExtension(object : InlineCompletionProvider {
            override val id = InlineCompletionProviderID("test")
            override fun isEnabled(event: InlineCompletionEvent) = true
            override suspend fun getSuggestion(request: InlineCompletionRequest) =
                InlineCompletionSingleSuggestion.build(elements = flowOf(InlineCompletionGrayTextElement("grey")))
        }, testRootDisposable)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            if (InlineCompletion.getHandlerOrNull(editor) == null) InlineCompletion.install(editor as EditorEx, scope)
            InlineCompletion.getHandlerOrNull(editor)!!
                .invoke(InlineCompletionEvent.DirectCall(editor, editor.caretModel.currentCaret))
            fun isShowing() = InlineCompletionContext.getOrNull(editor)?.isCurrentlyDisplaying() == true
            waitFor("the suggestion") { isShowing() }
            useLightBulb()

            escape()
            assertFalse("Esc still does its job", isShowing())
            escape()
            assertFalse(zen.isRevealed)
        } finally {
            InlineCompletion.remove(editor)
            scope.cancel()
        }
    }

    fun `test one that clears highlighted usages`() {
        val marks = mutableListOf<RangeHighlighter>()
        HighlightManager.getInstance(project)
            .addOccurrenceHighlight(editor, 0, 3, EditorColors.SEARCH_RESULT_ATTRIBUTES, HighlightManager.HIDE_BY_ESCAPE, marks)

        escape()
        assertFalse("Esc still does its job", marks.single().isValid)
        escape()
        assertFalse(zen.isRevealed)
        escape()
        assertTrue("the two after it count", zen.isRevealed)
    }

    fun `test one that ends a live template`() {
        TemplateManagerImpl.setTemplateTesting(testRootDisposable)
        val templates = TemplateManager.getInstance(project)
        val template = templates.createTemplate("", "")
        template.addVariable("A", ConstantNode("x"), true)
        template.addTextSegment(" ")
        template.addVariable("B", ConstantNode("y"), true)
        templates.startTemplate(editor, template)
        editor.selectionModel.removeSelection()
        assertNotNull(templates.getActiveTemplate(editor))

        escape()
        assertNull("Esc still does its job", templates.getActiveTemplate(editor))
        escape()
        assertFalse(zen.isRevealed)
        escape()
        assertTrue("the two after it count", zen.isRevealed)
    }

    fun `test one that goes to a popup`() {
        val popup = object : IdePopupEventDispatcher {
            override fun dispatch(event: AWTEvent) = false
            override fun getComponent(): Component = object : JPanel() {
                override fun isShowing() = true
            }
            override fun getPopupStream(): Stream<JBPopup> = Stream.empty()
            override fun requestFocus() = false
            override fun close() = false
            override fun setRestoreFocusSilently() = Unit
        }
        val popups = IdeEventQueue.getInstance().popupManager
        popups.push(popup)
        try {
            escape()
        } finally {
            popups.remove(popup)
        }
        onlyTheNextTwoCount()
    }

    fun `test one that goes to a menu`() {
        MenuSelectionManager.defaultManager().selectedPath = arrayOf(JPopupMenu())
        escape()
        MenuSelectionManager.defaultManager().clearSelectedPath()
        onlyTheNextTwoCount()
    }

    fun `test one that goes to a dialog`() {
        val dialog = JDialog(frame, true)
        focusedWindow = dialog
        escape()
        focusedWindow = null
        dialog.dispose()
        onlyTheNextTwoCount()
    }

    fun `test one that something other than an editor uses`() {
        focusOwner = JPanel()
        IdeEventQueue.getInstance().addDispatcher(consumeEscape { }, testRootDisposable)
        repeat(4) {
            escape()
            assertFalse(zen.isRevealed)
        }
    }

    fun `test one that closes what had the focus, such as a diff`() {
        val diff = EditorFactory.getInstance().createEditor(editor.document, project, EditorKind.DIFF)
        try {
            focusOwner = diff.contentComponent
            escape()
            focusOwner = editor.contentComponent
            onlyTheNextTwoCount()
        } finally {
            EditorFactory.getInstance().releaseEditor(diff)
        }
    }

    private fun onlyTheNextTwoCount() {
        escape()
        assertFalse(zen.isRevealed)
        escape()
        assertTrue(zen.isRevealed)
    }

    fun `test one that closes the search bar`() {
        EditorSearchSession.start(editor, project)

        escape()
        assertNull("Esc still does its job", EditorSearchSession.get(editor))
        escape()
        assertFalse(zen.isRevealed)
        escape()
        assertTrue("the two after it count", zen.isRevealed)
    }

    fun `test one from a tool window, where the first takes the focus to the editor`() {
        focusInToolWindow { focusOwner = editor.contentComponent }
        editor.selectionModel.setSelection(0, 5)
        zen.toggleRevealed()

        escape()
        assertTrue(zen.isRevealed)
        escape()
        assertFalse("even though it had a selection to clear", zen.isRevealed)
    }

    fun `test one that a program in the terminal gets`() {
        focusInToolWindow { }
        zen.toggleRevealed()

        repeat(4) {
            escape()
            assertTrue("so you can press it twice in vim", zen.isRevealed)
        }
    }

    fun `test one in a terminal in an editor tab`() {
        val terminal = EditorFactory.getInstance().createEditor(editor.document, project, EditorKind.CONSOLE)
        try {
            focusOwner = terminal.contentComponent
            repeat(4) {
                escape()
                assertFalse(zen.isRevealed)
            }
        } finally {
            EditorFactory.getInstance().releaseEditor(terminal)
        }
    }

    fun `test it can be switched off, and does nothing outside zen mode`() {
        settings.change { it.copy(doubleEscape = false) }
        doubleEscape()
        assertFalse(zen.isRevealed)
        settings.change { it.copy(doubleEscape = true) }
        doubleEscape()
        assertTrue(zen.isRevealed)

        leave()
        doubleEscape()
        assertFalse(zen.isRevealed)
    }

    /** Has the focus in a tool window. There, something consumes Esc and then does [onEscape]. */
    private fun focusInToolWindow(onEscape: () -> Unit) {
        val toolWindow = toolWindow("Terminal", BOTTOM, visible = false)
        toolWindow.activate(null)
        val inside = JPanel()
        toolWindow.component.add(inside)
        focusOwner = inside
        IdeEventQueue.getInstance().addDispatcher(consumeEscape { if (focusOwner === inside) onEscape() }, testRootDisposable)
    }

    private fun consumeEscape(then: () -> Unit) = object : IdeEventQueue.NonLockedEventDispatcher {
        override fun dispatch(e: AWTEvent): Boolean {
            if (e is KeyEvent && e.id == KeyEvent.KEY_PRESSED && e.keyCode == KeyEvent.VK_ESCAPE) {
                e.consume()
                then()
            }
            return false
        }
    }
}
