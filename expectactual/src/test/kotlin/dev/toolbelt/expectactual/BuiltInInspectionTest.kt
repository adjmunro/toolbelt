package dev.toolbelt.expectactual

import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.idea.codeInsight.inspections.KotlinNoActualForExpectInspection

class BuiltInInspectionTest : KmpTestCase() {
    fun dump(label: String, f: com.intellij.openapi.vfs.VirtualFile) {
        myFixture.configureFromExistingVirtualFile(f)
        myFixture.enableInspections(KotlinNoActualForExpectInspection())
        for (h in myFixture.doHighlighting()) if (h.severity.myVal > 10) println("XX $label ${h.severity} '${h.text}' ${h.description} fixes=" + h.findRegisteredQuickFix<String> { d, _ -> println("XX    fix: " + runCatching{d.action.text}); null })
    }

    fun `test explore`() {
        val f = addFile("shared/commonMain/a/Platform.kt", """
            package a
            expect fun none(): String
            expect fun ios(): String
            expect fun over(x: Int): String
            expect fun over(x: String): String
            expect val String.ext: Int
            expect class Whole { fun m() }
            expect class Alias
            expect class Member() { fun m(); val p: Int; class Nested; fun inh() }
            @OptionalExpectation expect annotation class Opt()
            expect enum class E { A, B }
        """.trimIndent())
        addFile("shared/iosMain/a/Platform.ios.kt", """
            package a
            actual fun ios(): String = ""
            actual fun over(x: Int): String = ""
            actual typealias Alias = String
        """.trimIndent())
        addFile("shared/jvmMain/a/Platform.jvm.kt", """
            package a
            actual fun ios(): String = ""
            actual fun over(x: Int): String = ""
            actual val String.ext: Int get() = 1
            actual typealias Alias = java.io.File
            open class Base { fun inh() {} }
            actual class Member : Base() { }
            actual enum class E { A }
        """.trimIndent()).also { dump("jvm", it) }
        dump("common", f)
    }
}
