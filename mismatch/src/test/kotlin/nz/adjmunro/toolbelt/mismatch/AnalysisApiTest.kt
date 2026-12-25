package nz.adjmunro.toolbelt.mismatch

import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import nz.adjmunro.toolbelt.core.testing.JvmProjectDescriptor
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.psi.KtProperty

/** Proves the Analysis API resolves the Kotlin stdlib and the JDK in the test IDE. */
class AnalysisApiTest : BasePlatformTestCase() {
    override fun getProjectDescriptor() = JvmProjectDescriptor

    // The Analysis API refuses to run on the EDT, so the test body runs off it.
    override fun runInDispatchThread() = false

    fun `test the inferred type of a stdlib call`() {
        assertEquals("kotlin/collections/List<kotlin/Int>", typeOf("val x = listOf(1)"))
    }

    fun `test a JDK type`() {
        assertEquals("java/io/IOException", typeOf("val x = java.io.IOException()"))
    }

    private fun typeOf(text: String): String {
        val file = myFixture.configureByText("a.kt", text)
        return runReadActionBlocking {
            val property = PsiTreeUtil.findChildOfType(file, KtProperty::class.java)!!
            analyze(property) { property.returnType.toString() }
        }
    }
}
