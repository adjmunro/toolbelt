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
import com.intellij.ide.ui.UISettings
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.editor.Caret
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.editor.actionSystem.EditorActionHandler
import com.intellij.openapi.editor.actionSystem.EditorActionHandlerBean
import com.intellij.openapi.editor.actionSystem.EditorActionManager
import com.intellij.openapi.editor.colors.EditorColors
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.extensions.LoadingOrder
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.ui.popup.IdePopupEventDispatcher
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.ToolWindowAnchor.BOTTOM
import com.intellij.openapi.wm.ToolWindowAnchor.LEFT
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.TestApplicationManager
import com.intellij.testFramework.replaceService
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.IdeFrame
import com.intellij.openapi.wm.WindowManager
import nz.adjmunro.toolbelt.core.ToolbeltSettings
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.AnActionWrapper
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.CustomShortcutSet
import com.intellij.openapi.actionSystem.KeyboardShortcut
import com.intellij.openapi.keymap.KeymapManager
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.ui.speedSearch.SpeedSearchSupply
import com.jediterm.terminal.ui.JediTermWidget
import com.maddyhome.idea.vim.KeyHandler
import com.maddyhome.idea.vim.action.VimShortcutKeyAction
import com.maddyhome.idea.vim.state.mode.Mode
import com.jediterm.terminal.ui.settings.DefaultSettingsProvider
import java.beans.PropertyChangeListener
import javax.swing.JComponent
import javax.swing.KeyStroke
import java.awt.AWTEvent
import java.awt.Component
import java.awt.DefaultKeyboardFocusManager
import java.awt.KeyboardFocusManager
import java.awt.Window
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import java.nio.file.Files
import java.util.stream.Stream
import javax.swing.JDialog
import javax.swing.JFrame
import javax.swing.JPanel
import javax.swing.JPopupMenu
import javax.swing.MenuSelectionManager
import javax.swing.SwingConstants
import javax.swing.SwingUtilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flowOf

/**
 * Which presses of Esc switch zen mode on and off. The IDE's own handling of Esc runs for real, in an editor that
 * thinks it has the focus.
 */
class DoubleEscapeTest : ZenTestCase() {
    private lateinit var editor: Editor

    /** Nothing here is on screen, so nothing can have the real focus. */
    private var focusOwner: Component? = null
    private var focusedWindow: Window? = null
    private lateinit var focusManager: KeyboardFocusManager

    /** Whether zen mode should be on by now. */
    private var on = true

    override fun setUp() {
        super.setUp()
        myFixture.configureByText("a.txt", "completion compliment com<caret>")
        editor = myFixture.editor
        focusOwner = editor.contentComponent
        val real = KeyboardFocusManager.getCurrentKeyboardFocusManager()
        focusManager = object : DefaultKeyboardFocusManager() {
            override fun getFocusOwner(): Component? = this@DoubleEscapeTest.focusOwner
            override fun getFocusedWindow(): Window? = this@DoubleEscapeTest.focusedWindow
        }
        KeyboardFocusManager.setCurrentKeyboardFocusManager(focusManager)
        Disposer.register(testRootDisposable) { KeyboardFocusManager.setCurrentKeyboardFocusManager(real) }
        frame.layeredPane.add(editor.component)
        useFrameAsMainWindow()
        enter()
    }

    private fun useFrameAsMainWindow() {
        zen.keys.mainWindow = { if (it === project) frame else null }
    }

    private fun assertSwitches() {
        on = !on
        waitFor("zen mode to turn ${if (on) "on" else "off"}") { zen.isOn == on }
        settle()
    }

    /** After an odd number of pairs at most, or one that wrongly switched could switch back unseen. */
    private fun assertStays(message: String = "") {
        giveItTime()
        assertEquals(message, on, zen.isOn)
    }

    private fun turnOff() {
        leave()
        on = false
    }

    /** Once in zen mode and once outside it, because the same presses count both ways. [action] switches once. */
    private fun bothWays(action: () -> Unit) = repeat(2) {
        pause()
        action()
    }

    /** What ends most tests, so that one about what doesn't count can't pass because nothing ever does. */
    private fun assertTheNextPairSwitches() {
        focusOwner = editor.contentComponent
        focusedWindow = null
        doubleEscape()
        assertSwitches()
    }

    /** After an Esc that did a job: it doesn't count, so it takes two more. */
    private fun assertOnlyTheNextTwoCount(message: String = "") {
        escape()
        assertStays(message)
        escape()
        assertSwitches()
    }

    fun `test twice in the editor switches, once doesn't, and neither is taken from the IDE`() = bothWays {
        assertFalse(escape().isConsumed)
        assertStays("once isn't enough")

        assertFalse(escape().isConsumed)
        assertSwitches()
    }

    fun `test a third Esc is only the first of the next pair`() = bothWays {
        escape()
        escape()
        assertSwitches()

        escape()
        assertStays()
    }

    fun `test two slow ones don't count`() = bothWays {
        escape()
        wait(350)
        escape()
        assertStays("too slow")

        pause()
        escape()
        wait(200)
        escape()
        assertSwitches()
    }

    fun `test another key or a click in between`() = bothWays {
        escape()
        key(KeyEvent.KEY_PRESSED, KeyEvent.VK_A, 'a')
        key(KeyEvent.KEY_RELEASED, KeyEvent.VK_A, 'a')
        escape()
        assertStays("a key")

        pause()
        escape()
        send(MouseEvent(JPanel(), MouseEvent.MOUSE_PRESSED, 0, InputEvent.BUTTON1_DOWN_MASK, 1, 1, 1, false, MouseEvent.BUTTON1))
        escape()
        assertStays("a click")

        pause()
        assertTheNextPairSwitches()
    }

    fun `test holding the key down`() = bothWays {
        // Few enough repeats that, counted as presses, they couldn't switch there and back.
        repeat(3) { key(KeyEvent.KEY_PRESSED, KeyEvent.VK_ESCAPE, ESC) }
        key(KeyEvent.KEY_RELEASED, KeyEvent.VK_ESCAPE, ESC)
        assertStays("a held key is one press")

        pause()
        escape()
        repeat(9) { key(KeyEvent.KEY_PRESSED, KeyEvent.VK_ESCAPE, ESC) }
        key(KeyEvent.KEY_RELEASED, KeyEvent.VK_ESCAPE, ESC)
        assertSwitches()
        assertStays("a tap and then a hold is one pair")
    }

    fun `test shift Esc is another shortcut`() = bothWays {
        escape(InputEvent.SHIFT_DOWN_MASK)
        escape(InputEvent.SHIFT_DOWN_MASK)
        assertStays()

        pause()
        assertTheNextPairSwitches()
    }

    fun `test one that clears the selection`() = bothWays {
        editor.selectionModel.setSelection(0, 5)

        escape()
        assertFalse("Esc still does its job", editor.selectionModel.hasSelection())
        assertOnlyTheNextTwoCount()
    }

    fun `test one that goes back to a single caret`() = bothWays {
        // The IDE keeps the newest caret, which the last round left at the start.
        editor.caretModel.moveToOffset(editor.document.textLength)
        editor.caretModel.addCaret(editor.offsetToVisualPosition(0), false)
        assertEquals(2, editor.caretModel.caretCount)

        escape()
        assertEquals("Esc still does its job", 1, editor.caretModel.caretCount)
        assertOnlyTheNextTwoCount()
    }

    /** A real bulb needs a window on screen. This one does the same: Esc is on while it shows, and does nothing. */
    private fun useLightBulb(onHide: () -> Unit = {}) {
        project.replaceService(IntentionsUI::class.java, object : IntentionsUIImpl(project) {
            override fun hide() {
                LightBulb.isShowing = false
                onHide()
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
        bothWays {
            LightBulb.isShowing = true
            assertTrue(escape().isConsumed)
            escape()
            assertSwitches()

            pause()
            LightBulb.isShowing = true
            editor.selectionModel.setSelection(0, 5)
            escape()
            escape()
            assertStays("but clearing a selection is still a job")
        }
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
            fun isShowing() = InlineCompletionContext.getOrNull(editor)?.isCurrentlyDisplaying() == true
            useLightBulb()
            bothWays {
                InlineCompletion.getHandlerOrNull(editor)!!
                    .invoke(InlineCompletionEvent.DirectCall(editor, editor.caretModel.currentCaret))
                waitFor("the suggestion") { isShowing() }
                LightBulb.isShowing = true

                escape()
                assertFalse("Esc still does its job", isShowing())
                assertOnlyTheNextTwoCount()
            }
        } finally {
            InlineCompletion.remove(editor)
            scope.cancel()
        }
    }

    fun `test one that clears highlighted usages`() = bothWays {
        val marks = mutableListOf<RangeHighlighter>()
        HighlightManager.getInstance(project)
            .addOccurrenceHighlight(editor, 0, 3, EditorColors.SEARCH_RESULT_ATTRIBUTES, HighlightManager.HIDE_BY_ESCAPE, marks)

        escape()
        assertFalse("Esc still does its job", marks.single().isValid)
        assertOnlyTheNextTwoCount()
    }

    fun `test one that ends a live template`() {
        TemplateManagerImpl.setTemplateTesting(testRootDisposable)
        val templates = TemplateManager.getInstance(project)
        val template = templates.createTemplate("", "")
        template.addVariable("A", ConstantNode("x"), true)
        template.addTextSegment(" ")
        template.addVariable("B", ConstantNode("y"), true)
        bothWays {
            templates.startTemplate(editor, template)
            editor.selectionModel.removeSelection()
            assertNotNull(templates.getActiveTemplate(editor))

            escape()
            assertNull("Esc still does its job", templates.getActiveTemplate(editor))
            assertOnlyTheNextTwoCount()
        }
    }

    fun `test one that goes to a popup`() = bothWays {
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
        assertOnlyTheNextTwoCount()
    }

    fun `test one that goes to a menu`() = bothWays {
        MenuSelectionManager.defaultManager().selectedPath = arrayOf(JPopupMenu())
        escape()
        MenuSelectionManager.defaultManager().clearSelectedPath()
        assertOnlyTheNextTwoCount()
    }

    fun `test one that goes to a modal dialog`() = bothWays {
        val dialog = JDialog(frame, true)
        focusedWindow = dialog
        escape()
        focusedWindow = null
        dialog.dispose()
        assertOnlyTheNextTwoCount()
    }

    fun `test one that something other than an editor uses`() = bothWays {
        val component = JPanel()
        frame.layeredPane.add(component)
        focusOwner = component
        val using = Disposer.newDisposable(testRootDisposable)
        IdeEventQueue.getInstance().addDispatcher(consumeEscape { }, using)
        repeat(3) { escape() }
        assertStays()

        Disposer.dispose(using)
        pause()
        assertTheNextPairSwitches()
    }

    /** A "Got It" tooltip takes the key to close, and leaves it unconsumed. */
    fun `test one that something takes from an editor without consuming it`() = bothWays {
        var open = true
        val tooltip = Disposer.newDisposable(testRootDisposable)
        IdeEventQueue.getInstance().addDispatcher(object : IdeEventQueue.NonLockedEventDispatcher {
            override fun dispatch(e: AWTEvent): Boolean {
                if (!open || !isEscapePress(e)) return false
                open = false
                return true
            }
        }, tooltip)

        escape()
        assertFalse("Esc still does its job", open)
        assertOnlyTheNextTwoCount()
        Disposer.dispose(tooltip)
    }

    /** The IDE's chain is asked first, and says it has nothing to do. */
    fun `test one that another action uses in an editor`() {
        val used = withAnotherActionOnEsc {
            bothWays {
                repeat(3) { assertTrue(escape().isConsumed) }
                assertStays()
            }
        }
        assertEquals("or this tests nothing", 6, used)
    }

    /** Runs [block] with an action of another's on Esc. Returns how often it ran. */
    private fun withAnotherActionOnEsc(block: () -> Unit): Int {
        var used = 0
        val action = object : DumbAwareAction() {
            override fun actionPerformed(e: AnActionEvent) {
                used++
            }
        }
        val id = "nz.adjmunro.toolbelt.zen.test"
        val keymap = KeymapManager.getInstance().activeKeymap
        ActionManager.getInstance().registerAction(id, action)
        keymap.addShortcut(id, KeyboardShortcut(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), null))
        try {
            block()
        } finally {
            keymap.removeAllActionShortcuts(id)
            ActionManager.getInstance().unregisterAction(id)
        }
        return used
    }

    /** A stand-in for IdeaVim that takes Esc in the editor. */
    private fun useVim(): VimShortcutKeyAction {
        val vim = VimShortcutKeyAction(editor)
        AnActionWrapper(vim).registerCustomShortcutSet(
            CustomShortcutSet(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0)), editor.contentComponent, testRootDisposable,
        )
        return vim
    }

    fun `test twice in Vim's normal mode`() {
        useVim()
        bothWays {
            assertTrue("or this tests nothing", escape().isConsumed)
            assertStays("once isn't enough")
            assertTrue(escape().isConsumed)
            assertSwitches()
        }
    }

    fun `test one that leaves another Vim mode or cancels a command`() {
        val vim = useVim()
        bothWays {
            vim.isBusy = true
            escape()
            assertFalse("Esc still does its job", vim.isBusy)
            assertOnlyTheNextTwoCount()
        }
    }

    /** The one press leaves insert mode and then runs the IDE's Esc as well. */
    fun `test one that leaves insert mode with Esc mapped to two of them`() {
        val vim = useVim()
        vim.isEscDoubled = true
        bothWays {
            vim.mode = Mode.INSERT()
            escape()
            assertOnlyTheNextTwoCount()
        }
    }

    /** After Ctrl-O it is normal mode, but Esc still has something to leave. */
    fun `test one in a normal mode that returns to insert or replace, with Esc mapped to two of them`() {
        val vim = useVim()
        vim.isEscDoubled = true
        bothWays {
            for (mode in listOf(Mode.NORMAL(isInsertPending = true), Mode.NORMAL(isReplacePending = true))) {
                pause()
                vim.mode = mode
                escape()
                assertOnlyTheNextTwoCount()
            }
        }
    }

    fun `test one that leaves insert mode while something else asks about the IDE's Esc`() {
        val vim = useVim()
        val handler = EditorActionManager.getInstance().getActionHandler(IdeActions.ACTION_EDITOR_ESCAPE)
        vim.onLeaving = { handler.isEnabled(editor, null, DataContext.EMPTY_CONTEXT) }
        bothWays {
            vim.mode = Mode.INSERT()
            escape()
            assertOnlyTheNextTwoCount()
        }
    }

    /** The IDE may look at its own Esc too before it gives the key to Vim. That says nothing about what Vim does. */
    fun `test one that leaves another Vim mode, after the IDE looked at its own Esc`() {
        val vim = useVim()
        val escape = EditorActionManager.getInstance().getActionHandler(IdeActions.ACTION_EDITOR_ESCAPE)
        var looks = 0
        vim.onUpdate = {
            assertFalse("or this tests nothing", escape.isEnabled(editor, null, it))
            looks++
        }
        bothWays {
            vim.isBusy = true
            escape()
            assertOnlyTheNextTwoCount()
        }
        assertTrue(looks > 0)
    }

    fun `test one that cancels a half-typed Vim mapping`() {
        val vim = useVim()
        bothWays {
            vim.mapping.hasKeys = true
            escape()
            assertFalse("Esc still does its job", vim.mapping.hasKeys)
            assertOnlyTheNextTwoCount()
        }
    }

    fun `test one that cancels a half-typed Vim command`() {
        val vim = useVim()
        bothWays {
            vim.command.isHalfTyped = true
            escape()
            assertFalse("Esc still does its job", vim.command.isHalfTyped)
            assertOnlyTheNextTwoCount()
        }
    }

    /** The IDE's chain runs for the bulb, and finds nothing to do, though Vim had already used the key. */
    fun `test one that cancels a half-typed Vim command with a light bulb showing`() {
        val vim = useVim()
        useLightBulb()
        bothWays {
            LightBulb.isShowing = true
            vim.command.isHalfTyped = true
            escape()
            assertOnlyTheNextTwoCount()
        }
    }

    fun `test what Vim did with one press says nothing about the next`() {
        val vim = useVim()
        bothWays {
            vim.isEnabled = true
            vim.command.isHalfTyped = true
            escape()
            vim.isEnabled = false
            assertTheNextPairSwitches()

            vim.isEnabled = true
            pause()
            escape()
            vim.isEnabled = false
            withAnotherActionOnEsc {
                escape()
                assertStays("something else used the second")
            }
            pause()
            assertTheNextPairSwitches()
        }
    }

    fun `test one that clears a selection, by Vim or by the IDE`() {
        val vim = useVim()
        bothWays {
            for (own in listOf(true, false)) {
                pause()
                vim.hasOwnSelection = own
                editor.selectionModel.setSelection(0, 5)
                escape()
                assertFalse("Esc still does its job", editor.selectionModel.hasSelection())
                escape()
                assertStays("Vim's own: $own")
            }
            pause()
            assertTheNextPairSwitches()
        }
    }

    fun `test one in Vim that closes something of the IDE's`() {
        useVim()
        bothWays {
            EditorSearchSession.start(editor, project)
            escape()
            assertNull("Esc still does its job", EditorSearchSession.get(editor))
            assertOnlyTheNextTwoCount()
        }
    }

    fun `test Vim installed but switched off`() {
        useVim().isEnabled = false
        bothWays {
            assertFalse(escape().isConsumed)
            escape()
            assertSwitches()
        }
    }

    fun `test an IdeaVim that has changed inside`() {
        useVim()
        for (failure in listOf(IllegalStateException(), NoSuchMethodError())) {
            KeyHandler.failure = failure
            try {
                repeat(3) { escape() }
                assertStays("doesn't count, and doesn't fail")
            } finally {
                KeyHandler.failure = null
            }
        }
        pause()
        assertTheNextPairSwitches()
    }

    fun `test twice in a file that can't be changed`() {
        (editor as EditorEx).isViewer = true
        bothWays { assertTheNextPairSwitches() }
    }

    fun `test one that closes what had the focus, such as a diff`() {
        val diff = EditorFactory.getInstance().createEditor(editor.document, project, EditorKind.DIFF)
        try {
            frame.layeredPane.add(diff.component)
            bothWays {
                focusOwner = diff.contentComponent
                escape()
                focusOwner = editor.contentComponent
                assertOnlyTheNextTwoCount()
            }
        } finally {
            EditorFactory.getInstance().releaseEditor(diff)
        }
    }

    fun `test one that closes the search bar`() = bothWays {
        EditorSearchSession.start(editor, project)

        escape()
        assertNull("Esc still does its job", EditorSearchSession.get(editor))
        assertOnlyTheNextTwoCount()
    }

    /** Someone who opened Project with ⌘1 presses it to get back to the code. */
    fun `test one that takes the focus from a tool window to the editor doesn't count, not even as the first`() {
        val focus = focusInToolWindow { focusOwner = editor.contentComponent }
        bothWays {
            focus()
            escape()
            assertOnlyTheNextTwoCount()
        }
    }

    fun `test twice in a tool window`() {
        val toolWindow = toolWindow("Project", LEFT, visible = false)
        val inside = JPanel()
        toolWindow.component.add(inside)
        bothWays {
            // With the focus, or zen mode hides it again.
            toolWindow.activate(null)
            settle()
            assertTrue(toolWindow.isVisible)
            assertSame("or this tests nothing", frame, SwingUtilities.getWindowAncestor(inside))
            focusOwner = inside
            repeat(3) { escape() }
            assertStays()

            pause()
            assertTheNextPairSwitches()
        }
    }

    fun `test one that a program in the terminal gets`() {
        val focus = focusInToolWindow { }
        bothWays {
            focus()
            repeat(3) { escape() }
            assertStays("so you can press it twice in vim")

            pause()
            assertTheNextPairSwitches()
        }
    }

    fun `test one in a terminal in an editor tab`() {
        val terminal = EditorFactory.getInstance().createEditor(editor.document, project, EditorKind.CONSOLE)
        try {
            frame.layeredPane.add(terminal.component)
            bothWays {
                focusOwner = terminal.contentComponent
                repeat(3) { escape() }
                assertStays()

                pause()
                assertTheNextPairSwitches()
            }
        } finally {
            EditorFactory.getInstance().releaseEditor(terminal)
        }
    }

    /** As a dialog that isn't modal, and as a diff, a palette or a tool window in a window of its own. */
    fun `test in a window other than the main one`() = bothWays {
        for (window in listOf(JDialog(frame, false), JFrame())) {
            val inside = JPanel()
            window.contentPane.add(inside)
            focusOwner = inside
            focusedWindow = window
            pause()
            repeat(3) { escape() }
            assertStays(window.javaClass.simpleName)

            // The first one closes it, so only the second was for the editor.
            pause()
            escape()
            focusOwner = editor.contentComponent
            focusedWindow = null
            escape()
            assertStays("closing a ${window.javaClass.simpleName}")
            window.dispose()
        }
        pause()
        assertTheNextPairSwitches()
    }

    fun `test with no file open it can be left, or you would be stuck, but not turned on`() {
        val files = FileEditorManager.getInstance(project)
        val file = myFixture.file.virtualFile
        val inside = JPanel()
        frame.layeredPane.add(inside)
        files.closeFile(file)
        focusOwner = inside

        doubleEscape()
        assertSwitches()
        doubleEscape()
        assertStays("there would be nothing left on screen")

        editor = files.openTextEditor(OpenFileDescriptor(project, file), true)!!
        frame.layeredPane.add(editor.component)
        pause()
        assertTheNextPairSwitches()
    }

    /** Outside the editor area the IDE takes every Esc to put the focus back in it, editor or not. */
    fun `test with no file open it can be left though the IDE consumes the key`() {
        closeTheFile()
        val inside = JPanel()
        frame.layeredPane.add(inside)
        consumeAsTheIdeDoes()

        focusOwner = inside
        doubleEscape()
        assertSwitches()
        doubleEscape()
        assertStays("but not turned on")

        // Nothing focused, so the key is the window's own.
        turnOff()
        enter()
        on = true
        focusOwner = null
        focusedWindow = frame
        doubleEscape()
        assertSwitches()
    }

    fun `test with no file open it can be left from a tool window, but not turned on`() {
        closeTheFile()
        val inside = JPanel()
        val focus = focusInProject(inside)

        focus()
        doubleEscape()
        assertSwitches()
        focus()
        doubleEscape()
        assertStays()
    }

    fun `test with no file open it can be left from an editor in a tool window`() {
        val message = EditorFactory.getInstance().createEditor(EditorFactory.getInstance().createDocument("text"), project)
        try {
            closeTheFile()
            // The stand-in finds an editor only through the open files, so the IDE's chain would never be asked.
            TestApplicationManager.getInstance()
                .setDataProvider({ if (CommonDataKeys.EDITOR.`is`(it)) message else null }, testRootDisposable)
            focusInProject(message.component, message.contentComponent)()
            doubleEscape()
            assertSwitches()
        } finally {
            EditorFactory.getInstance().releaseEditor(message)
        }
    }

    fun `test with no file open, one that closes a tool window's speed search doesn't count`() {
        closeTheFile()
        var searching = false
        val inside = JPanel()
        val search = object : SpeedSearchSupply() {
            override fun isPopupActive() = searching
            override fun matchingFragments(text: String) = null
            override fun refreshSelection() = Unit
            override fun addChangeListener(listener: PropertyChangeListener) = Unit
            override fun removeChangeListener(listener: PropertyChangeListener) = Unit
            override fun findAndSelectElement(searchQuery: String) = Unit
        }
        search.installSupplyTo(inside, false)
        focusInProject(inside)()
        // As the search's own key listener does.
        focusManager.addKeyEventPostProcessor {
            if (isEscapePress(it)) searching = false
            false
        }

        searching = true
        escape()
        assertFalse(searching)
        assertOnlyTheNextTwoCount()
    }

    fun `test with no file open, a terminal in a tool window still keeps its Esc`() {
        closeTheFile()
        val console = EditorFactory.getInstance().createEditor(editor.document, project, EditorKind.CONSOLE)
        val terminal = JediTermWidget(DefaultSettingsProvider())
        try {
            for ((id, component, focus) in listOf(
                Triple("Terminal", JPanel(), null),
                Triple("Run", console.component, console.contentComponent),
                Triple("Services", terminal, terminal.terminalPanel),
            )) {
                focusInTool(id, component, focus ?: component)()
                pause()
                repeat(3) { escape() }
                assertStays(id)
            }
        } finally {
            terminal.close()
            EditorFactory.getInstance().releaseEditor(console)
        }
    }

    fun `test with nothing focused it can be left, but not turned on`() {
        focusOwner = null
        val other = JFrame()
        focusedWindow = other
        doubleEscape()
        assertStays("another window")
        other.dispose()

        focusedWindow = null
        doubleEscape()
        assertSwitches()
        doubleEscape()
        assertStays()

        focusedWindow = frame
        doubleEscape()
        assertStays("also in the main window")
    }

    fun `test a file that is only open in another window is not enough to turn it on`() {
        turnOff()
        val other = JFrame()
        other.contentPane.add(editor.component)
        val inside = JPanel()
        frame.layeredPane.add(inside)
        focusOwner = inside
        doubleEscape()
        assertStays()

        frame.layeredPane.add(editor.component)
        other.dispose()
        pause()
        assertTheNextPairSwitches()
    }

    fun `test off, on and off again by double Esc alone puts everything back each time`() {
        turnOff()
        settings.change { it.copy(hideTabs = true) }
        val before = Bars(toolbar = true, navigationBar = false, statusBar = true, buttonStrips = true, tabs = SwingConstants.LEFT)
        setBars(before)
        toolWindow("Project", LEFT)
        toolWindow("Structure", LEFT, split = true)
        toolWindow("Terminal", BOTTOM)
        val shown = visible()

        repeat(3) {
            doubleEscape()
            assertSwitches()
            assertEquals(everythingHidden.copy(tabs = UISettings.TABS_NONE), bars)
            assertEmpty(visible())

            doubleEscape()
            assertSwitches()
            assertEquals(before, bars)
            assertEquals(shown, visible())
            waitFor("the record to go") { !Files.exists(ZenFile.path) }
        }
    }

    fun `test four quick Escs end up where they started`() {
        toolWindow("Project", LEFT, visible = false)
        repeat(4) { escape() }
        settle()
        waitFor("zen mode to be on again") { zen.isOn }
        giveItTime()
        assertTrue(zen.isOn)

        escape()
        escape()
        settle()
        assertFalse("the pairs do switch", zen.isOn)

        turnOff()
        val before = bars
        pause()
        escape()
        escape()
        settle()
        escape()
        escape()
        assertStays()
        assertEquals(before, bars)
        assertFalse(Files.exists(ZenFile.path))
    }

    fun `test a second pair while it is still being turned on calls it off`() {
        turnOff()
        toolWindow("Project", LEFT)
        val before = bars
        zen.set(true)
        assertFalse("it takes a moment", zen.isOn)

        // Leaving, so it needs no open file or focus.
        focusOwner = null
        doubleEscape()

        settle()
        assertStays()
        assertEquals(before, bars)
        assertEquals(setOf("Project"), visible())
        waitFor("the record to go") { !Files.exists(ZenFile.path) }

        pause()
        assertTheNextPairSwitches()
    }

    fun `test turned on in the menu and off with double Esc, and the other way round`() {
        turnOff()
        val before = bars
        val item = ActionManager.getInstance().getAction("nz.adjmunro.toolbelt.zen.Toggle")
        fun choose() = item.actionPerformed(TestActionEvent.createTestEvent(item))

        choose()
        assertSwitches()
        doubleEscape()
        assertSwitches()
        assertEquals(before, bars)

        doubleEscape()
        assertSwitches()
        choose()
        assertSwitches()
        assertEquals(before, bars)
    }

    fun `test left on when the IDE stopped, it is left with double Esc after the start`() {
        turnOff()
        toolWindow("Project", LEFT)
        val before = bars
        enter()
        on = true

        killAndRestart()
        useFrameAsMainWindow()
        doubleEscape()
        assertSwitches()
        assertEquals(before, bars)
        assertEquals(setOf("Project"), visible())
    }

    fun `test Esc is counted once however often zen mode has been on`() {
        turnOff()
        enter()
        leave()
        doubleEscape()
        assertSwitches()

        val old = zen
        killAndRestart()
        useFrameAsMainWindow()
        doubleEscape()
        assertSwitches()
        assertTrue("nobody is listening for the old one", old.isOn)
        doubleEscape()
        assertSwitches()
    }

    /** Everywhere else here says itself which window that is. */
    fun `test the main window is the one the window manager has for the project`() {
        turnOff()
        // A new one, which asks the IDE.
        killAndRestart()
        ApplicationManager.getApplication()
            .replaceService(WindowManager::class.java, windowManagerWith(frame), testRootDisposable)

        bothWays { assertTheNextPairSwitches() }
    }

    /** The IDE's own for a test, except that it knows [main] as this project's window. */
    private fun windowManagerWith(main: JFrame): WindowManager {
        val real = WindowManager.getInstance()
        return object : WindowManager() {
            override fun getFrame(project: Project?) = if (project === this@DoubleEscapeTest.project) main else null
            override fun isAlphaModeSupported() = real.isAlphaModeSupported
            override fun setAlphaModeRatio(window: Window, ratio: Float) = real.setAlphaModeRatio(window, ratio)
            override fun isAlphaModeEnabled(window: Window) = real.isAlphaModeEnabled(window)
            override fun setAlphaModeEnabled(window: Window, state: Boolean) = real.setAlphaModeEnabled(window, state)
            override fun doNotSuggestAsParent(window: Window) = real.doNotSuggestAsParent(window)
            override fun suggestParentWindow(project: Project?) = real.suggestParentWindow(project)
            override fun getStatusBar(project: Project) = real.getStatusBar(project)
            override fun getIdeFrame(project: Project?) = real.getIdeFrame(project)
            override fun isInsideScreenBounds(x: Int, y: Int, width: Int) = real.isInsideScreenBounds(x, y, width)
            override fun getAllProjectFrames() = real.allProjectFrames
            override fun findVisibleFrame() = real.findVisibleFrame()
            override fun isFullScreenSupportedInCurrentOS() = real.isFullScreenSupportedInCurrentOS
            override fun requestUserAttention(frame: IdeFrame, critical: Boolean) = real.requestUserAttention(frame, critical)
            override fun getFocusedComponent(window: Window) = real.getFocusedComponent(window)
            override fun getFocusedComponent(project: Project?) = real.getFocusedComponent(project)
            override fun getMostRecentFocusedWindow() = real.mostRecentFocusedWindow
        }
    }

    fun `test switching it off just after a pair stops the switch`() {
        doubleEscape()
        settings.change { it.copy(doubleEscape = false) }
        assertStays()
    }

    fun `test it can be switched off`() {
        settings.change { it.copy(doubleEscape = false) }
        doubleEscape()
        assertStays("in zen mode")
        turnOff()
        doubleEscape()
        assertStays("outside it")

        settings.change { it.copy(doubleEscape = true) }
        bothWays { assertTheNextPairSwitches() }
    }

    fun `test switching the feature off, and on again`() {
        ToolbeltSettings.getInstance().setEnabled(ZenFeature.id, false)
        waitFor("zen mode to end") { !zen.isOn }
        on = false
        doubleEscape()
        assertStays()

        ToolbeltSettings.getInstance().setEnabled(ZenFeature.id, true)
        assertStays()
        bothWays { assertTheNextPairSwitches() }
    }

    fun `test Esc is left alone while double Esc is not wanted`() {
        var hidden = 0
        useLightBulb { hidden++ }
        fun hiddenByEsc(): Int {
            hidden = 0
            LightBulb.isShowing = true
            pause()
            escape()
            return hidden
        }

        assertEquals("in zen mode", 1, hiddenByEsc())
        settings.change { it.copy(doubleEscape = false) }
        assertEquals("switched off", 0, hiddenByEsc())
        settings.change { it.copy(doubleEscape = true) }

        turnOff()
        assertEquals("outside zen mode", 1, hiddenByEsc())
        settings.change { it.copy(doubleEscape = false) }
        assertEquals("switched off", 0, hiddenByEsc())
        settings.change { it.copy(doubleEscape = true) }
        ToolbeltSettings.getInstance().setEnabled(ZenFeature.id, false)
        assertEquals("feature off", 0, hiddenByEsc())
    }

    private fun closeTheFile() = FileEditorManager.getInstance(project).closeFile(myFixture.file.virtualFile)

    private fun focusInProject(component: JComponent, focus: Component = component) = focusInTool("Project", component, focus)

    /**
     * A tool window holding [component], in which the IDE consumes Esc as it really does. The result puts the focus on
     * [focus].
     */
    private fun focusInTool(id: String, component: JComponent, focus: Component): () -> Unit {
        val toolWindow = toolWindow(id, LEFT, visible = false)
        toolWindow.component.add(component)
        consumeAsTheIdeDoes()
        return {
            // With the focus, or zen mode hides it again.
            toolWindow.activate(null)
            settle()
            assertSame("or this tests nothing", frame, SwingUtilities.getWindowAncestor(focus))
            focusOwner = focus
        }
    }

    /** As the IDE's own post processor, which puts the focus in the editor, and takes the key even with none. */
    private fun consumeAsTheIdeDoes() = focusManager.addKeyEventPostProcessor {
        if (isEscapePress(it)) it.consume()
        false
    }

    private fun isEscapePress(e: AWTEvent) =
        e is KeyEvent && e.id == KeyEvent.KEY_PRESSED && e.keyCode == KeyEvent.VK_ESCAPE

    /**
     * A tool window in which something consumes Esc and then does [onEscape]. The result puts the focus there, which
     * opens it if need be.
     */
    private fun focusInToolWindow(onEscape: () -> Unit): () -> Unit {
        val toolWindow = toolWindow("Terminal", BOTTOM, visible = false)
        val inside = JPanel()
        toolWindow.component.add(inside)
        IdeEventQueue.getInstance().addDispatcher(consumeEscape({ focusOwner === inside }, onEscape), testRootDisposable)
        return {
            toolWindow.activate(null)
            focusOwner = inside
        }
    }

    private fun consumeEscape(wanted: () -> Boolean = { true }, then: () -> Unit) = object : IdeEventQueue.NonLockedEventDispatcher {
        override fun dispatch(e: AWTEvent): Boolean {
            if (e is KeyEvent && e.id == KeyEvent.KEY_PRESSED && e.keyCode == KeyEvent.VK_ESCAPE && wanted()) {
                e.consume()
                then()
            }
            return false
        }
    }
}
