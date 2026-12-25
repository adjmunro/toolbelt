package nz.adjmunro.toolbelt.brackets

import com.intellij.configurationStore.deserialize
import com.intellij.configurationStore.serialize
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.ex.EditorSettingsExternalizable
import com.intellij.openapi.editor.impl.DocumentMarkupModel
import com.intellij.openapi.extensions.DefaultPluginDescriptor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.options.ConfigurableEP
import com.intellij.psi.PsiDocumentManager
import com.intellij.serviceContainer.ComponentManagerImpl
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.util.ui.UIUtil
import java.awt.Point
import javax.swing.JCheckBox
import javax.swing.JSlider
import javax.swing.JTextField

/** The feature's switch, its settings, and what is left behind in the editor. */
class SwitchingTest : BracketsTestCase() {
    private val code = "class A<T> {\n    fun a() {\n        f(x[1])\n        f(2)\n    }\n}"

    fun `test switching off cleans the open editor at once and gives the IDE its guides`() {
        open("a.kt", code)
        change { copy(restrained = true) }
        myFixture.doHighlighting()
        assertNotEmpty(brackets())
        assertEmpty(platformGuides())

        setFeature(false)
        assertEmpty(brackets())
        assertEmpty(guides())
        assertEquals("", faded())
        assertNull(EditorScope.of(myFixture.editor))

        myFixture.doHighlighting()
        assertEmpty(brackets())
        assertNotEmpty(platformGuides())
    }

    fun `test switching off and on again brings everything back`() {
        open("a.kt", code)
        val expected = coloured() to guideLines()
        setFeature(false)
        myFixture.doHighlighting()
        setFeature(true)
        myFixture.doHighlighting()

        assertEquals(expected, coloured() to guideLines())
        assertEmpty(platformGuides())
    }

    fun `test the caret and scrolling don't ask for settings that are gone while the plugin is unloaded`() {
        open("a.kt", code)
        change { copy(restrained = true) }
        myFixture.doHighlighting()
        val application = ApplicationManager.getApplication() as ComponentManagerImpl
        val old = settings
        application.unregisterService(BracketsSettings::class.java)
        try {
            // Asking for the settings now fails, as it does in an IDE that is unloading the plugin.
            myFixture.editor.caretModel.moveToOffset(code.indexOf("x[1]") + 2)
            assertTrue(faded().isNotEmpty())
            (myFixture.editor as EditorEx).scrollPane.viewport.viewPosition = Point(0, 10)
        } finally {
            application.registerServiceInstance(BracketsSettings::class.java, old, DefaultPluginDescriptor("test"))
        }
    }

    fun `test IDE guides from before come back even without an edit`() {
        setFeature(false)
        open("a.kt", code)
        val before = platformGuides().size
        assertTrue(before > 0)

        setFeature(true)
        myFixture.doHighlighting()
        assertEmpty(platformGuides())
        setFeature(false)
        assertEquals(before, platformGuides().size)
        myFixture.doHighlighting()
        assertEquals(before, platformGuides().size)
    }

    private fun ideGuideRanges() = platformGuides().map { it.startOffset to it.endOffset }.sortedBy { it.first }

    fun `test IDE guides all come back after a deletion that was undone`() {
        for (giveBack in listOf({ setFeature(false) }, { change { copy(passiveGuides = false, activeGuide = false) } })) {
            setFeature(false)
            open("a.kt", code)
            val expected = ideGuideRanges()
            assertNotEmpty(expected)
            settings.update(BracketsSettings.Data())
            setFeature(true)
            myFixture.doHighlighting()

            deleteAndUndo(code.substringAfter("{\n").substringBeforeLast("}")) { myFixture.doHighlighting() }
            myFixture.doHighlighting()
            giveBack()
            myFixture.doHighlighting()
            assertEquals(expected, ideGuideRanges())
        }
    }

    fun `test IDE guides return when both of ours are off, and brackets stay`() {
        open("a.kt", code)
        change { copy(passiveGuides = false, activeGuide = false) }
        myFixture.doHighlighting()

        assertEmpty(guides())
        assertNotEmpty(brackets())
        assertNotEmpty(platformGuides())
    }

    fun `test the user's own guide setting is never written`() {
        val editorSettings = EditorSettingsExternalizable.getInstance()
        val shown = editorSettings.isIndentGuidesShown
        try {
            for (value in listOf(true, false)) {
                editorSettings.isIndentGuidesShown = value
                open("a.kt", code)
                assertNotEmpty(guides())
                assertEquals(value, editorSettings.isIndentGuidesShown)
                assertEquals(value, myFixture.editor.settings.isIndentGuidesShown)
                setFeature(false)
                myFixture.doHighlighting()
                assertEquals(value, platformGuides().isNotEmpty())
                setFeature(true)
            }
        } finally {
            editorSettings.isIndentGuidesShown = shown
        }
    }

    fun `test each kind has its own toggle and the others keep their depth`() {
        open("a.kt", code)
        fun check(expected: String, with: BracketsSettings.Data.() -> BracketsSettings.Data) {
            settings.update(BracketsSettings.Data().with())
            myFixture.doHighlighting()
            assertEquals(expected, coloured().replace("\n", "").replace("    ", ""))
        }
        check("class A<1T>1 {1fun a(2)2 {2f(3x[41]4)3f(32)3}2}1") { this }
        check("class A<1T>1 {1fun a() {2f(x[41]4)f(2)}2}1") { copy(round = false) }
        check("class A<1T>1 {1fun a(2)2 {2f(3x[1])3f(32)3}2}1") { copy(square = false) }
        check("class A<1T>1 {fun a(2)2 {f(3x[41]4)3f(32)3}}") { copy(curly = false) }
        check("class A<T> {1fun a(2)2 {2f(3x[41]4)3f(32)3}2}1") { copy(angle = false) }
    }

    fun `test the tag toggle`() {
        change { copy(tags = false) }
        assertColours("a.xml", "<a><b/></a>", "<a><b/></a>")
    }

    fun `test a file over the size limit keeps the IDE's look`() {
        change { copy(maxFileSizeKb = 1) }
        open("a.kt", code + "\n//" + "x".repeat(1024))
        assertEmpty(brackets())
        assertEmpty(guides())
        assertNotEmpty(platformGuides())

        change { copy(maxFileSizeKb = 2) }
        myFixture.doHighlighting()
        assertNotEmpty(brackets())
        assertEmpty(platformGuides())
    }

    fun `test a split shares one set of highlighters and closing it keeps them`() {
        open("a.kt", code)
        val count = documentHighlighters().size
        val factory = EditorFactory.getInstance()
        val split = factory.createEditor(myFixture.editor.document, project, EditorKind.MAIN_EDITOR)
        val service = project.getService(BracketsService::class.java)
        try {
            WriteCommandAction.runWriteCommandAction(project) { myFixture.editor.document.insertString(0, "val x = f(1)\n") }
            PsiDocumentManager.getInstance(project).commitAllDocuments()
            // As the daemon does it: one pass per editor, side by side.
            val passes = listOf(myFixture.editor, split).map { editor ->
                ApplicationManager.getApplication().executeOnPooledThread {
                    runReadActionBlocking { service.update(myFixture.file, editor) }
                }
            }
            for (pass in passes) PlatformTestUtil.waitForFuture(pass, 30_000)
            assertEquals(count + 2, documentHighlighters().size)
        } finally {
            factory.releaseEditor(split)
        }
        assertEquals(count + 2, documentHighlighters().size)
    }

    fun `test closing and reopening a file does not double its highlighters`() {
        open("a.kt", code)
        val file = myFixture.file.virtualFile
        val expected = coloured() to documentHighlighters().size
        FileEditorManager.getInstance(project).closeFile(file)
        myFixture.openFileInEditor(file)
        myFixture.doHighlighting()
        assertEquals(expected, coloured() to documentHighlighters().size)
        assertEmpty(platformGuides())
    }

    fun `test switching off also cleans a file that was closed`() {
        open("a.kt", code)
        val document = myFixture.editor.document
        FileEditorManager.getInstance(project).closeFile(myFixture.file.virtualFile)
        setFeature(false)
        val left = DocumentMarkupModel.forDocument(document, project, true).allHighlighters
        assertEmpty(left.filter { it.textAttributesKey in BracketColors.KEYS || it.customRenderer is GuideRenderer })
    }

    fun `test consoles and previews are left alone`() {
        open("a.kt", code)
        val factory = EditorFactory.getInstance()
        for (kind in listOf(EditorKind.CONSOLE, EditorKind.PREVIEW)) {
            val editor = factory.createEditor(myFixture.editor.document, project, kind)
            try {
                assertNull(BracketsPassFactory().createHighlightingPass(myFixture.file, editor))
                assertFalse(PlatformGuides.replacedIn(editor))
            } finally {
                factory.releaseEditor(editor)
            }
        }
    }

    fun `test a read-only file is coloured`() {
        myFixture.configureByText("a.kt", code)
        myFixture.editor.document.setReadOnly(true)
        try {
            myFixture.doHighlighting()
            assertNotEmpty(brackets())
        } finally {
            myFixture.editor.document.setReadOnly(false)
        }
    }

    fun `test settings survive being saved and loaded`() {
        val data = BracketsSettings.Data(
            round = false, square = false, curly = false, angle = false, tags = false,
            passiveGuides = false, activeGuide = false, restrained = true, fadedOpacity = 65, maxFileSizeKb = 42,
        )
        assertEquals(data, serialize(data)!!.deserialize(BracketsSettings.Data::class.java))
    }

    fun `test the settings page sits under Toolbelt and applies a change`() {
        val entry = Configurable.APPLICATION_CONFIGURABLE.extensionList.single { it.id == "nz.adjmunro.toolbelt.settings.brackets" }
        assertEquals("nz.adjmunro.toolbelt.settings", entry.parentId)
        val page = (entry as ConfigurableEP<*>).createConfigurable() as BracketsConfigurable
        try {
            val component = page.createComponent()!!
            val boxes = UIUtil.findComponentsOfType(component, JCheckBox::class.java)
            page.reset()
            assertFalse(page.isModified)
            boxes.single { it.text.startsWith("Square") }.isSelected = false
            boxes.single { it.text.startsWith("Fade") }.isSelected = true
            UIUtil.findComponentOfType(component, JSlider::class.java)!!.value = 65
            UIUtil.findComponentOfType(component, JTextField::class.java)!!.text = "42"
            assertTrue(page.isModified)
            assertEquals("nothing changes before Apply", BracketsSettings.Data(), settings.state)
            page.apply()
            assertEquals(BracketsSettings.Data(square = false, restrained = true, fadedOpacity = 65, maxFileSizeKb = 42), settings.state)
            assertFalse(page.isModified)
        } finally {
            page.disposeUIResources()
        }
    }
}
