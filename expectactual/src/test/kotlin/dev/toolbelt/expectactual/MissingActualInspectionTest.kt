package dev.toolbelt.expectactual

import com.intellij.codeInsight.daemon.impl.HighlightInfo
import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.runInEdtAndWait
import dev.toolbelt.core.ToolbeltSettings
import org.jetbrains.kotlin.idea.codeInsight.inspections.KotlinNoActualForExpectInspection

class MissingActualInspectionTest : KmpTestCase() {
    fun `test the IDE's error stays alone on the line and gains the fix`() {
        myFixture.enableInspections(KotlinNoActualForExpectInspection(), MissingActualInspection())
        open(addFile("shared/commonMain/a/A.kt", "package a\n<caret>expect fun a()"))

        val problem = problemsOnExpect().single()
        assertEquals(HighlightSeverity.ERROR, problem.severity)
        assertTrue(problem.description, problem.description.startsWith("No actual for expect declaration in module(s)"))
        assertEquals(1, fixes().size)
    }

    fun `test it warns by itself when the IDE's inspection is off`() {
        myFixture.enableInspections(MissingActualInspection())
        open(addFile("shared/commonMain/a/A.kt", "package a\n<caret>expect fun a()"))
        addFile("shared/iosMain/a/A.ios.kt", "package a\nactual fun a() {}")

        assertEquals("No actual for android, jvm", problemsOnExpect().single().description)
        assertEquals(1, fixes().size)
    }

    fun `test the preview shows the first new file and writes nothing`() {
        myFixture.enableInspections(KotlinNoActualForExpectInspection(), MissingActualInspection())
        addFile("shared/jvmMain/a/A.jvm.kt", "package a\nactual fun a() {}")
        addFile("shared/androidMain/a/A.android.kt", "package a\nactual fun a() {}")
        open(addFile("shared/commonMain/a/A.kt", "package a\n<caret>expect fun a()"))

        assertEquals("actual fun a() {\n    TODO(\"Not yet implemented\")\n}", myFixture.getIntentionPreviewText(fixes().single())?.trim())
        assertNull(findFile("shared/iosMain/a/A.ios.kt"))
    }

    fun `test nothing to say about a covered or optional expect`() {
        myFixture.enableInspections(MissingActualInspection())
        open(addFile("shared/iosMain/a/A.kt", "package a\n<caret>expect fun a()\n@OptionalExpectation expect annotation class B()"))
        addFile("shared/iosArm64Main/a/A.arm.kt", "package a\nactual fun a() {}")
        addFile("shared/iosSimulatorArm64Main/a/A.sim.kt", "package a\nactual fun a() {}")

        assertEmpty(problemsOnExpect())
        assertEmpty(fixes())
    }

    fun `test an incomplete class is left to the IDE's error on the actual class`() {
        myFixture.enableInspections(MissingActualInspection())
        open(addFile("shared/iosMain/a/A.kt", "package a\n<caret>expect class A { fun a() }"))
        addFile("shared/iosArm64Main/a/A.arm.kt", "package a\nactual class A").also { actual ->
            addFile("shared/iosSimulatorArm64Main/a/A.sim.kt", "package a\nactual class A { actual fun a() {} }")
            assertEmpty(problemsOnExpect())
            open(actual)
        }
        assertTrue(highlights().any { "NO_ACTUAL_CLASS_MEMBER_FOR_EXPECTED_CLASS" in it.description.orEmpty() })
    }

    fun `test the option and the feature toggle turn it off and on again`() {
        myFixture.enableInspections(MissingActualInspection())
        open(addFile("shared/commonMain/a/A.kt", "package a\n<caret>expect fun a()"))

        withSettings({ inspection = false }) {
            runInEdtAndWait { ExpectActualRefresh.everywhere() }
            assertEmpty(problemsOnExpect())
        }
        runInEdtAndWait { ExpectActualRefresh.everywhere() }
        assertEquals(1, problemsOnExpect().size)
        runInEdtAndWait { ToolbeltSettings.getInstance().setEnabled("expectactual", false) }
        assertEmpty(problemsOnExpect())
        runInEdtAndWait { ToolbeltSettings.getInstance().setEnabled("expectactual", true) }
        assertEquals(1, problemsOnExpect().size)
    }

    private fun open(file: VirtualFile) {
        myFixture.configureFromExistingVirtualFile(file)
        val caret = myFixture.editor.document.text.indexOf("<caret>")
        if (caret >= 0) {
            edit(file) { it.replace("<caret>", "") }
            runInEdtAndWait { myFixture.editor.caretModel.moveToOffset(caret) }
        }
    }

    private fun highlights(): List<HighlightInfo> = myFixture.doHighlighting()

    private fun problemsOnExpect(): List<HighlightInfo> = highlights().filter {
        it.severity >= HighlightSeverity.WEAK_WARNING && it.text == "expect" && "IN_BETA" !in it.description.orEmpty()
    }

    private fun fixes(): List<IntentionAction> = myFixture.filterAvailableIntentions("Create all missing actuals in")
}
