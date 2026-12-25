package nz.adjmunro.toolbelt.expectactual

import com.intellij.codeInsight.daemon.LineMarkerInfo.LineMarkerGutterIconRenderer
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.runInEdtAndWait
import nz.adjmunro.toolbelt.core.ToolbeltSettings

class CoverageLineMarkerTest : KmpTestCase() {
    fun `test the tooltip counts targets and names the missing ones`() {
        addFile("shared/iosMain/a/A.ios.kt", "package a\nactual fun some() {}\nactual fun all() {}")
        addFile("shared/jvmMain/a/A.jvm.kt", "package a\nactual fun all() {}")
        addFile("shared/androidMain/a/A.android.kt", "package a\nactual fun all() {}")

        assertMarkers(
            addFile("shared/commonMain/a/A.kt", "package a\nexpect fun none()\nexpect fun some()\nexpect fun all()\nfun plain() {}"),
            "none: Actuals for 0 of 4 targets<br>Missing: android, iosArm64, iosSimulatorArm64, jvm",
            "some: Actuals for 2 of 4 targets<br>Missing: android, jvm",
            "all: Actuals for all 4 targets",
        )
    }

    fun `test a member gets an icon only where an actual class lacks it`() {
        addFile("shared/iosArm64Main/a/A.arm.kt", "package a\nactual class Box { actual fun one() {} }")
        addFile("shared/iosSimulatorArm64Main/a/A.sim.kt", "package a\nactual class Box { actual fun one() {}\nactual fun two() {} }")

        assertMarkers(
            addFile("shared/iosMain/a/A.kt", "package a\nexpect class Box { fun one()\nfun two() }"),
            "Box: Actuals for 1 of 2 targets<br>iosArm64 lacks two()",
            "two: Actuals for 1 of 2 targets<br>Missing: iosArm64",
        )
    }

    fun `test a single target is not counted`() {
        val file = addFile("shared/commonTest/a/A.kt", "package a\nexpect fun one()\nexpect fun two()")
        addFile("shared/jvmTest/a/A.jvm.kt", "package a\nactual fun one() {}")
        assertMarkers(file, "one: Has its actual", "two: Actuals for 0 of 1 targets<br>Missing: jvm")

        withSettings({ testSourceSets = false }) {
            runInEdtAndWait { ExpectActualRefresh.everywhere() }
            assertMarkers(file)
        }
    }

    fun `test an optional expectation counts as complete`() = assertMarkers(
        addFile("shared/iosMain/a/A.kt", "package a\n@OptionalExpectation expect annotation class Hint()"),
        "Hint: Optional, no actual needed",
    )

    fun `test no icons on actuals, nor when the option or the feature is off`() {
        assertMarkers(addFile("shared/jvmMain/a/B.jvm.kt", "package a\nactual fun one() {}"))
        val file = addFile("shared/commonMain/a/A.kt", "package a\nexpect fun one()")
        assertEquals(1, markers(file).size)

        withSettings({ gutterIcons = false }) {
            runInEdtAndWait { ExpectActualRefresh.everywhere() }
            assertMarkers(file)
        }
        runInEdtAndWait { ToolbeltSettings.getInstance().setEnabled("expectactual", false) }
        assertMarkers(file)
        runInEdtAndWait { ToolbeltSettings.getInstance().setEnabled("expectactual", true) }
        assertEquals(1, markers(file).size)
    }

    private fun assertMarkers(file: VirtualFile, vararg expected: String) = assertEquals(expected.toList(), markers(file))

    /** Ours only: the IDE has its own icon on the same lines. */
    private fun markers(file: VirtualFile): List<String> {
        myFixture.configureFromExistingVirtualFile(file)
        val gutters = myFixture.findAllGutters().filter { it.icon is CoverageIcon }.map { it as LineMarkerGutterIconRenderer<*> }
        return runReadActionBlocking {
            gutters.sortedBy { it.lineMarkerInfo.startOffset }.map {
                "${it.lineMarkerInfo.element!!.text}: ${it.tooltipText!!.removeSurrounding("<html>", "</html>")}"
            }
        }
    }
}
