package nz.adjmunro.toolbelt.exceptions

import com.intellij.codeInsight.daemon.impl.HighlightInfo
import com.intellij.codeInspection.InspectionManager
import com.intellij.codeInspection.ProblemDescriptor
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.roots.ContentEntry
import com.intellij.openapi.roots.ModifiableRootModel
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.testFramework.fixtures.DefaultLightProjectDescriptor
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl
import com.intellij.util.concurrency.AppExecutorUtil
import java.io.File
import nz.adjmunro.toolbelt.core.ToolbeltSettings
import nz.adjmunro.toolbelt.core.testing.JvmProjectDescriptor
import nz.adjmunro.toolbelt.core.testing.settleProjectSystem

/** The JDK and stdlib of [JvmProjectDescriptor], plus coroutines, OkHttp, Okio, kotlin.test and JUnit. */
object LibrariesProjectDescriptor : DefaultLightProjectDescriptor() {
    override fun getSdk(): Sdk = JvmProjectDescriptor.sdk

    override fun configureModule(module: Module, model: ModifiableRootModel, contentEntry: ContentEntry) {
        JvmProjectDescriptor.configureModule(module, model, contentEntry)
        for (jar in System.getProperty("toolbelt.fixture.libraries").split(File.pathSeparator)) {
            PsiTestUtil.newLibrary(File(jar).name).classesRoot(jar).addTo(model)
        }
    }
}

/**
 * Highlights a file with the real inspection. `<w>` marks what it should underline, and a sample
 * that doesn't compile fails the test.
 */
abstract class CheckedExceptionsTestCase : BasePlatformTestCase() {
    override fun getProjectDescriptor(): LightProjectDescriptor = LibrariesProjectDescriptor

    override fun setUp() {
        super.setUp()
        settleProjectSystem(project)
        // The inspection reads the source of project functions that take a lambda.
        (myFixture as CodeInsightTestFixtureImpl).allowTreeAccessForAllFiles()
        myFixture.enableInspections(CheckedExceptionsInspection())
        myFixture.addFileToProject(
            "io.kt",
            """
            import java.io.*
            @Throws(IOException::class) fun io(): Int = 1
            @Throws(java.sql.SQLException::class) fun sql(): Int = 1
            """.trimIndent(),
        )
    }

    override fun tearDown() {
        try {
            ToolbeltSettings.getInstance().loadState(ToolbeltSettings.Data())
            ExceptionsSettings.getInstance().loadState(ExceptionsSettings.Data())
            IgnoredExceptions.getInstance(project).loadState(IgnoredExceptions.Data())
            LambdaNote.entries.forEach { note ->
                project.guessProjectDir()?.findChild(note.fileName)?.let { file -> runWriteActionAndWait { file.delete(this) } }
            }
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    protected fun check(code: String, fileName: String = "Test.kt") {
        open(code.replace("<w>", "").replace("</w>", ""), fileName)
        assertEquals(code.trimIndent(), marked())
    }

    protected fun open(code: String, fileName: String = "Test.kt") {
        myFixture.configureByText(fileName, code.trimIndent())
    }

    /** The open file with `<w>` around each warning. */
    protected fun marked(): String {
        val text = StringBuilder(myFixture.editor.document.text)
        for (warning in warnings().sortedByDescending { it.startOffset }) {
            text.insert(warning.endOffset, "</w>").insert(warning.startOffset, "<w>")
        }
        return text.toString()
    }

    protected fun messages(code: String): List<String> {
        open(code)
        return warnings().map { it.description }
    }

    protected fun warnings(): List<HighlightInfo> {
        val infos = myFixture.doHighlighting()
        assertEmpty("The sample doesn't compile", infos.filter { it.severity >= HighlightSeverity.ERROR }.map { "${it.text}: ${it.description}" })
        return infos.filter { it.description?.startsWith("Unhandled ") == true }.sortedBy { it.startOffset }
    }

    /** Runs the inspection on the open file the way Inspect Code does, without an editor. */
    protected fun runInspection(): List<ProblemDescriptor> {
        val file = myFixture.file
        val run = ReadAction.nonBlocking<List<ProblemDescriptor>> {
            CheckedExceptionsInspection().processFile(file, InspectionManager.getInstance(project))
        }
        return PlatformTestUtil.waitForFuture(run.inSmartMode(project).submit(AppExecutorUtil.getAppExecutorService()), 120_000)!!
    }

    /** What the fixes at the first warning are called, without the platform's own. */
    protected fun fixNames(code: String, fileName: String = "Test.kt"): List<String> {
        open(code, fileName)
        myFixture.editor.caretModel.moveToOffset(warnings().first().startOffset)
        return myFixture.availableIntentions.map { it.text }.filter { name -> OURS.any(name::startsWith) }
    }

    protected fun applyFix(name: String, code: String, expected: String) {
        open(code)
        myFixture.editor.caretModel.moveToOffset(warnings().first().startOffset)
        myFixture.launchAction(myFixture.findSingleIntention(name))
        myFixture.checkResult(expected.trimIndent())
    }

    private companion object {
        val OURS = listOf("Add catch", "Surround with try/catch", "Add @Throws", "Lambda of", "Ignore ")
    }
}
