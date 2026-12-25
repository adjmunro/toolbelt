package nz.adjmunro.toolbelt.exceptions

import com.intellij.codeInspection.LocalInspectionEP
import com.intellij.codeInspection.ex.LocalInspectionToolWrapper
import com.intellij.configurationStore.deserialize
import com.intellij.configurationStore.serialize
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.options.ConfigurableEP
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.util.ui.UIUtil
import javax.swing.JCheckBox
import javax.swing.JTextArea
import nz.adjmunro.toolbelt.core.ToolbeltSettings

/** What the user can switch, ignore, suppress or explain. */
class ExceptionsSettingsTest : CheckedExceptionsTestCase() {
    private val warned = "fun f() { <w>io</w>() }"
    private val quiet = "fun f() { io() }"

    private fun ignore(vararg patterns: String) {
        IgnoredExceptions.getInstance(project).patterns = patterns.toList()
    }

    fun `test switching the feature off and on again updates the open file`() {
        open(quiet)
        assertEquals(warned, marked())
        ToolbeltSettings.getInstance().setEnabled(ExceptionsFeature.id, false)
        assertEquals(quiet, marked())
        ToolbeltSettings.getInstance().setEnabled(ExceptionsFeature.id, true)
        assertEquals(warned, marked())
    }

    fun `test the inspection is registered and on by default`() {
        val tool = LocalInspectionEP.LOCAL_INSPECTION.extensionList
            .single { it.implementationClass == CheckedExceptionsInspection::class.java.name }
        assertEquals("ToolbeltCheckedExceptions", tool.shortName)
        assertTrue(tool.enabledByDefault)
        assertNotNull("the description page", LocalInspectionToolWrapper(tool).loadDescription())
    }

    fun `test the ignore list`() {
        for (pattern in listOf("java.io.IOException", "java.io.*", "java.**", "java.io.**")) {
            ignore(pattern)
            assertEquals(pattern, emptyList<String>(), messages(quiet))
        }
        for (pattern in listOf("java.lang.Exception", "java.lang.Throwable", "kotlin.Exception", "java.*", "java.io.FileNotFoundException", "ja.**")) {
            ignore(pattern)
            assertEquals(pattern, listOf("Unhandled IOException"), messages(quiet))
        }
        ignore("java.io.IOException")
        check("fun f() { throw java.io.FileNotFoundException() }")
        ignore("kotlin.Exception")
        check("fun f() { throw Exception() }")
    }

    fun `test the ignore fix`() {
        applyFix("Ignore IOException in this project", quiet, quiet)
        val expected = listOf("java.lang.InterruptedException", "java.io.IOException")
        assertEquals(expected, IgnoredExceptions.getInstance(project).patterns)
        assertEmpty(warnings())
        IgnoredExceptions.getInstance(project).add("java.io.IOException")
        assertEquals("the second time changes nothing", expected, IgnoredExceptions.getInstance(project).patterns)
    }

    fun `test InterruptedException is ignored until the user takes it off the list`() {
        val code = "import kotlinx.coroutines.*\nfun f() { runBlocking { }; Thread.sleep(1) }"
        assertEmpty(messages(code))
        ignore()
        assertEquals(listOf("Unhandled InterruptedException", "Unhandled InterruptedException"), messages(code))
    }

    fun `test an emptied ignore list is still empty after a restart`() {
        fun restarted(): List<String> {
            val saved = serialize(IgnoredExceptions.getInstance(project).state)
            // With nothing saved the IDE calls noStateLoaded() and the defaults stay.
            val after = IgnoredExceptions()
            if (saved != null) after.loadState(saved.deserialize(IgnoredExceptions.Data::class.java))
            return after.patterns
        }
        assertEquals("never changed", listOf("java.lang.InterruptedException"), restarted())
        ignore()
        assertEquals("emptied", emptyList<String>(), restarted())
        ignore("java.io.IOException")
        assertEquals("replaced", listOf("java.io.IOException"), restarted())
    }

    fun `test suppression with either ID`() {
        check("@Suppress(\"CheckedExceptionsKotlin\") $quiet")
        check("@Suppress(\"ToolbeltCheckedExceptions\") $quiet")
        check("@file:Suppress(\"CheckedExceptionsKotlin\")\n$quiet")
        check("@Suppress(\"SomethingElse\") $warned")
    }

    fun `test scripts are skipped`() {
        // The fixture won't highlight a script, so run the inspection on its own.
        open(quiet, "a.kt")
        assertSize(1, runInspection())
        open("io()", "a.kts")
        assertEmpty(runInspection())
    }

    fun `test test sources are skipped until asked for`() {
        val tests = myFixture.tempDirFixture.findOrCreateDir("tests")
        PsiTestUtil.addSourceRoot(module, tests, true)
        try {
            val file = myFixture.addFileToProject("tests/SomeTest.kt", quiet).virtualFile
            myFixture.configureFromExistingVirtualFile(file)
            assertEquals(quiet, marked())
            ExceptionsSettings.getInstance().checkTests = true
            recheckOpenFiles()
            assertEquals(warned, marked())
        } finally {
            PsiTestUtil.removeSourceRoot(module, tests)
        }
    }

    fun `test the dotfiles`() {
        myFixture.addFileToProject("Helper.java", "public class Helper { public static void later(Runnable r) {} }")
        myFixture.addFileToProject("p/later.kt", "package p\nvar saved: () -> Unit = {}\nfun later(block: () -> Unit) { saved = block }\nfun ignored(block: () -> Unit) { saved = block }")
        val code = "import p.*\nfun f() { later { <w>io</w>() }; ignored { <w>io</w>() } }"
        check(code)
        assertDoesntContain(fixNames(code.replace("<w>", "").replace("</w>", "")), "Add @Throws(IOException::class) to 'f'")

        myFixture.addFileToProject(".ignore.throws", "p.ignored block\n")
        myFixture.addFileToProject(".callthough.throws", "some.other.function x\np.later   block")
        check("import p.*\nfun f() { later { <w>io</w>() }; ignored { io() } }")
        assertContainsElements(fixNames("import p.*\nfun f() { later { io() } }"), "Add @Throws(IOException::class) to 'f'")
    }

    fun `test editing a dotfile updates the open file`() {
        val file = myFixture.addFileToProject(".ignore.throws", "").virtualFile
        open(LATER)
        assertSize(1, warnings())
        runWriteActionAndWait { VfsUtil.saveText(file, "later b\n") }
        assertEmpty(warnings())
        runWriteActionAndWait { VfsUtil.saveText(file, "") }
        assertSize(1, warnings())
    }

    fun `test the lambda fixes write the dotfiles`() {
        val code = "class A { val x by lazy { io() } }"
        applyFix("Lambda of 'lazy' runs in place", code, code)
        assertEquals("kotlin.lazy initializer\n", dotfile(LambdaNote.RUNS_IN_PLACE))
        applyFix("Lambda of 'later' handles exceptions", LATER, LATER)
        assertEquals("later b\n", dotfile(LambdaNote.CATCHES_EVERYTHING))
        assertEmpty(warnings())

        LambdaNotes.add(project, LambdaNote.CATCHES_EVERYTHING, "a.b", "c")
        assertEquals("later b\na.b c\n", dotfile(LambdaNote.CATCHES_EVERYTHING))
    }

    fun `test the lambda fixes add a line to a dotfile without a final newline`() {
        myFixture.addFileToProject(".ignore.throws", "a.b c")
        applyFix("Lambda of 'later' handles exceptions", LATER, LATER)
        assertEquals("a.b c\nlater b\n", dotfile(LambdaNote.CATCHES_EVERYTHING))
        assertEmpty(warnings())
    }

    fun `test Csense's annotations`() {
        for (packageName in listOf("csense.kotlin.annotations.exceptions", "org.csenseoss.kotlin.annotations.exceptions")) {
            myFixture.addFileToProject("$packageName.kt", "package $packageName\nannotation class RethrowsExceptions\nannotation class CatchesExceptions")
            check(
                """
                import java.io.*
                import $packageName.*
                var saved: () -> Unit = {}
                fun a(@RethrowsExceptions b: () -> Unit) { saved = b }
                fun b(@CatchesExceptions b: () -> Unit) { saved = b }
                fun c() { a { <w>io</w>() } }
                @Throws(IOException::class) fun d() { a { io() } }
                fun e() { b { io() } }
                """,
            )
        }
    }

    fun `test Csense's settings are read once`() {
        val csense = PropertiesComponent.getInstance()
        val keys = listOf("CsenseCheckedExceptionKotlinV2ignoreRuntimeExceptions", "CsenseCheckedExceptionKotlinV2ignoreTestExceptions")
        try {
            val untouched = ExceptionsSettings().apply { noStateLoaded() }
            assertEquals(UncheckedMode.NEVER, untouched.unchecked)
            assertFalse(untouched.checkTests)

            keys.forEach { csense.setValue(it, false, true) }
            val imported = ExceptionsSettings().apply { noStateLoaded() }
            assertEquals(UncheckedMode.DECLARED_OR_THROWN, imported.unchecked)
            assertTrue(imported.checkTests)
        } finally {
            keys.forEach(csense::unsetValue)
        }
    }

    fun `test the options survive being saved and loaded`() {
        val changed = ExceptionsSettings.Data(UncheckedMode.DECLARED, checkTests = true, importedCsense = true)
        assertEquals(changed, serialize(changed)!!.deserialize(ExceptionsSettings.Data::class.java))
        // With nothing to save, the IDE would import from Csense again on every start.
        assertNotNull(serialize(ExceptionsSettings().apply { noStateLoaded() }.state))
    }

    fun `test the ignore list survives being saved and loaded`() {
        ignore("java.io.*", "java.sql.SQLException")
        val xml = serialize(IgnoredExceptions.getInstance(project).state)!!
        assertEquals(listOf("java.io.*", "java.sql.SQLException"), xml.deserialize(IgnoredExceptions.Data::class.java).patterns)
    }

    fun `test the settings page`() {
        val extension = Configurable.PROJECT_CONFIGURABLE.getExtensions(project).single { it.id == "nz.adjmunro.toolbelt.settings.exceptions" }
        assertEquals("nz.adjmunro.toolbelt.settings", extension.parentId)
        val page = (extension as ConfigurableEP<*>).createConfigurable() as Configurable
        try {
            val component = page.createComponent()!!
            page.reset()
            assertFalse(page.isModified)
            UIUtil.findComponentsOfType(component, JTextArea::class.java).single().text = " java.io.* \n\njava.sql.SQLException"
            UIUtil.findComponentsOfType(component, JCheckBox::class.java).single { it.text == "Check test sources" }.isSelected = true
            assertTrue(page.isModified)
            assertEquals("nothing changes before Apply", listOf("java.lang.InterruptedException"), IgnoredExceptions.getInstance(project).patterns)
            page.apply()
        } finally {
            page.disposeUIResources()
        }
        assertEquals(listOf("java.io.*", "java.sql.SQLException"), IgnoredExceptions.getInstance(project).patterns)
        assertTrue(ExceptionsSettings.getInstance().checkTests)
        check(quiet)
    }

    private fun dotfile(note: LambdaNote): String =
        VfsUtil.loadText(myFixture.findFileInTempDir(note.fileName) ?: error("no ${note.fileName}"))

    private companion object {
        const val LATER = "var saved: () -> Unit = {}\nfun later(b: () -> Unit) { saved = b }\nfun f() { later { io() } }"
    }
}
