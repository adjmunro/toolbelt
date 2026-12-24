package dev.toolbelt.expectactual

import com.intellij.testFramework.common.timeoutRunBlocking

class CoverageTest : KmpTestCase() {
    fun `test an actual covers its own target and an intermediate one covers every target below`() {
        addFile("shared/commonMain/a/Platform.kt", "package a\nexpect fun ios(): String\nexpect fun jvm(): String")
        addFile("shared/iosMain/a/Platform.ios.kt", "package a\nactual fun ios() = \"\"")
        addFile("shared/jvmMain/a/Platform.jvm.kt", "package a\nactual fun jvm() = \"\"")

        assertRows(
            "ios(): String: android=MISSING, iosArm64=PRESENT, iosSimulatorArm64=PRESENT, jvm=MISSING",
            "jvm(): String: android=MISSING, iosArm64=MISSING, iosSimulatorArm64=MISSING, jvm=PRESENT",
        )
    }

    fun `test an expect in an intermediate source set needs only the targets below it`() {
        addFile("shared/iosMain/a/Ios.kt", "package a\nexpect fun device(): String")
        addFile("shared/iosArm64Main/a/Ios.arm.kt", "package a\nactual fun device() = \"\"")

        assertRows("device(): String: iosArm64=PRESENT, iosSimulatorArm64=MISSING")
    }

    fun `test android and jvm share a source set, and a source set without targets is ignored`() {
        addFile("core/commonMain/a/Core.kt", "package a\nexpect fun core()")
        addFile("core/jvmCommonMain/a/Core.jvmCommon.kt", "package a\nactual fun core() {}")

        assertRows("core(): android=PRESENT, js=MISSING, jvm=PRESENT")
    }

    fun `test an actual in another Gradle module does not count`() {
        addFile("shared/commonMain/a/A.kt", "package a\nexpect fun here()")
        addFile("core/jvmMain/a/A.kt", "package a\nactual fun here() {}")

        assertRows("here(): android=MISSING, iosArm64=MISSING, iosSimulatorArm64=MISSING, jvm=MISSING")
    }

    fun `test overloads, extensions and properties are told apart`() {
        addFile(
            "shared/iosMain/a/A.kt",
            """
            package a
            expect fun show(x: Int)
            expect fun show(x: String)
            expect fun String.show()
            expect val String.size2: Int
            expect val size2: Int
            """.trimIndent(),
        )
        addFile(
            "shared/iosArm64Main/a/A.arm.kt",
            "package a\nactual fun show(x: String) {}\nactual fun String.show() {}\nactual val String.size2: Int get() = 1",
        )
        addFile("shared/iosSimulatorArm64Main/a/A.sim.kt", "package a\nactual fun show(x: Int) {}\nactual val size2 = 1")

        assertRows(
            "show(x: Int): iosArm64=MISSING, iosSimulatorArm64=PRESENT",
            "show(x: String): iosArm64=PRESENT, iosSimulatorArm64=MISSING",
            "String.show(): iosArm64=PRESENT, iosSimulatorArm64=MISSING",
            "String.size2: Int: iosArm64=PRESENT, iosSimulatorArm64=MISSING",
            "size2: Int: iosArm64=MISSING, iosSimulatorArm64=PRESENT",
        )
    }

    fun `test a type alias is an actual for a whole class`() {
        addFile("shared/iosMain/a/A.kt", "package a\nexpect class Text { val length: Int }")
        addFile("shared/iosArm64Main/a/A.arm.kt", "package a\nactual typealias Text = String")
        addFile("shared/iosSimulatorArm64Main/a/A.sim.kt", "package a\nactual class Text { actual val length = 1 }")

        assertRows("Text: iosArm64=PRESENT, iosSimulatorArm64=PRESENT")
    }

    fun `test a missing class does not list its members, an incomplete one does`() {
        addFile(
            "shared/iosMain/a/A.kt",
            """
            package a
            expect class Box(size: Int) {
                constructor()
                fun open()
                fun close()
                val size: Int
                class Lid { fun lift() }
            }
            """.trimIndent(),
        )
        addFile(
            "shared/iosArm64Main/a/A.arm.kt",
            """
            package a
            actual class Box actual constructor(actual val size: Int) {
                actual fun open() {}
                actual class Lid
            }
            """.trimIndent(),
        )

        assertRows(
            "Box: iosArm64=INCOMPLETE, iosSimulatorArm64=MISSING",
            "Box.constructor(): iosArm64=MISSING",
            "Box.close(): iosArm64=MISSING",
            "Box.Lid.lift(): iosArm64=MISSING",
        )
    }

    fun `test inherited members, implicit constructors and enum entries count as there`() {
        addFile(
            "shared/iosMain/a/A.kt",
            "package a\nexpect class Child() { fun inherited() }\nexpect enum class Level { LOW, HIGH }",
        )
        addFile(
            "shared/iosArm64Main/a/A.arm.kt",
            "package a\nopen class Base { fun inherited() {} }\nactual class Child : Base()\nactual enum class Level { LOW, HIGH }",
        )
        addFile("shared/iosSimulatorArm64Main/a/A.sim.kt", "package a\nactual class Child { actual fun inherited() {} }\nactual enum class Level { LOW }")

        assertRows(
            "Child: iosArm64=PRESENT, iosSimulatorArm64=PRESENT",
            "Level: iosArm64=PRESENT, iosSimulatorArm64=INCOMPLETE",
            "Level.HIGH: iosArm64=PRESENT, iosSimulatorArm64=MISSING",
        )
    }

    fun `test an optional expectation is never missing`() {
        addFile("shared/iosMain/a/A.kt", "package a\n@OptionalExpectation expect annotation class Hint()")

        assertRows("Hint: iosArm64=OPTIONAL, iosSimulatorArm64=OPTIONAL")
    }

    fun `test test source sets use the target's column and can be left out`() {
        addFile("shared/commonTest/a/T.kt", "package a\nexpect fun runTest()")

        assertRows("runTest(): jvm=MISSING")
        withSettings({ testSourceSets = false }) { assertRows() }
    }

    fun `test a row says where the declaration is, without annotations, comments or docs`() {
        addFile(
            "shared/iosMain/a/A.kt",
            "package a\n\n/** Doc */\n@Deprecated(\"x\")\ninternal expect fun <T> greet(\n    name: String = \"you\", // who\n    all: List<T>\n): String",
        )

        val row = rows().single()
        assertEquals("internal expect fun <T> greet(name: String = \"you\", all: List<T>): String", row.signature)
        assertEquals("shared/src/iosMain/kotlin/a/A.kt", row.path)
        assertEquals(5, row.line)
        assertEquals(":shared", row.gradleProject)
        assertEquals("iosMain", row.sourceSet)
    }

    private fun assertRows(vararg expected: String) =
        assertEquals(expected.joinToString("\n"), rows().joinToString("\n") { "${it.label}: ${it.summary()}" })

    private fun rows(): List<ExpectRow> = timeoutRunBlocking {
        val scanner = ExpectScanner(project)
        scanner.rows(scanner.filesWithExpects()).values.flatten()
    }
}
