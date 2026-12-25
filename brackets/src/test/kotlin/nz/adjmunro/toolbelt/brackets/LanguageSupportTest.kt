package nz.adjmunro.toolbelt.brackets

import com.intellij.psi.PsiErrorElement
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import org.jetbrains.kotlin.idea.base.plugin.KotlinPluginMode
import org.jetbrains.kotlin.idea.base.plugin.KotlinPluginModeProvider

/** Proves the test IDE parses every language the brackets need. */
class LanguageSupportTest : BasePlatformTestCase() {
    // Deprecated because build 262 has only K2 left, so no mode switch is needed either.
    @Suppress("DEPRECATION")
    fun `test Kotlin runs in K2 mode`() {
        assertEquals(KotlinPluginMode.K2, KotlinPluginModeProvider.currentPluginMode)
    }

    fun `test Kotlin`() = assertParses("a.kt", "fun <T> f(x: List<T>) { x.map { \"${'$'}{it}\" } }", "kotlin")

    fun `test Kotlin script`() = assertParses("a.kts", "println(listOf(1))", "kotlin")

    fun `test Java`() = assertParses("A.java", "class A<T> { int[] x = {1}; }", "JAVA")

    fun `test Groovy`() = assertParses("a.groovy", "def f(List<String> x) { [x] }", "Groovy")

    fun `test TOML`() = assertParses("a.toml", "[a]\nb = { c = [1] }", "TOML")

    fun `test YAML`() = assertParses("a.yaml", "a: { b: [1] }", "yaml")

    fun `test JSON`() = assertParses("a.json", "{\"a\": [1]}", "JSON")

    fun `test XML`() = assertParses("a.xml", "<a><b/></a>", "XML")

    fun `test HTML`() = assertParses("a.html", "<html><body></body></html>", "HTML")

    private fun assertParses(name: String, text: String, languageId: String) {
        val file = myFixture.configureByText(name, text)
        assertEquals(languageId, file.language.id)
        assertEmpty(PsiTreeUtil.findChildrenOfType(file, PsiErrorElement::class.java))
    }
}
