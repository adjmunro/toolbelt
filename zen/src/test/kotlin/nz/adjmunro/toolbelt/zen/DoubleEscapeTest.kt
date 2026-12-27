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
import com.intellij.testFramework.replaceService
import nz.adjmunro.toolbelt.core.ToolbeltSettings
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

    /** Whether zen mode should be on by now. */
    private var on = true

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
