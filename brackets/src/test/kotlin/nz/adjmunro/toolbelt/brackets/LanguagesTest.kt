package nz.adjmunro.toolbelt.brackets

import com.intellij.codeInsight.daemon.ProblemHighlightFilter
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl

/** Which brackets get a colour, and which depth, per language. */
class LanguagesTest : BracketsTestCase() {
    private val d = '$'

    fun `test Kotlin nests all kinds together`() = assertColours(
        "a.kt",
        "class A<T> { fun f(x: List<T>) { x[f(1)] } }",
        "class A<1T>1 {1 fun f(2x: List<3T>3)2 {2 x[3f(41)4]3 }2 }1",
    )

    fun `test Kotlin less than and greater than are not brackets`() = assertColours(
        "a.kt", "val x = f(a < b && c > d)", "val x = f(1a < b && c > d)1",
    )

    fun `test Kotlin type arguments of a call`() = assertColours(
        "a.kt", "val x = f<Map<A, List<B>>>(1)", "val x = f<1Map<2A, List<3B>3>2>1(11)1",
    )

    fun `test Kotlin comments are left alone, links in KDoc included`() = assertColours(
        "a.kt",
        "/** See [A] and (b). */\nclass A() // (c)\n/* [d] */",
        "/** See [A] and (b). */\nclass A(1)1 // (c)\n/* [d] */",
    )

    fun `test Kotlin strings are left alone but templates are not`() = assertColours(
        "a.kt",
        "val x = \"(a) $d{f(1)} [b]\" + \"\"\"{c} $d{ g[2] }\"\"\"",
        "val x = \"(a) $d{1f(21)2}1 [b]\" + \"\"\"{c} $d{1 g[22]2 }1\"\"\"",
    )

    fun `test Kotlin multi-dollar template`() = assertColours(
        "a.kt", "val x = $d$d\"\"\"{a} $d{b} $d$d{f(1)}\"\"\"", "val x = $d$d\"\"\"{a} $d{b} $d$d{1f(21)2}1\"\"\"",
    )

    fun `test Kotlin character literals are left alone`() = assertColours("a.kt", "val x = f('(')", "val x = f(1'(')1")

    fun `test Kotlin script`() {
        // The test IDE has no script definitions, without which it refuses to highlight any script.
        ExtensionTestUtil.maskExtensions(ProblemHighlightFilter.EP_NAME, emptyList(), testRootDisposable)
        // Loading the script's configuration writes to the workspace model whenever it likes. The fixture forbids
        // writes while highlighting and then waits for ever.
        (myFixture as CodeInsightTestFixtureImpl).canChangeDocumentDuringHighlighting(true)
        assertColours("a.kts", "listOf(1).map { it }", "listOf(11)1.map {1 it }1")
    }

    fun `test depth starts again after seven`() = assertColours(
        "a.kt", "val x = ((((((((1))))))))", "val x = (1(2(3(4(5(6(7(11)1)7)6)5)4)3)2)1",
    )

    fun `test Java`() = assertColours(
        "A.java",
        "class A<T> { /** {@link B[]} (x) */ int[] a = {1}; Map<K, List<V>> m = new M<>(\"(\"); boolean b = x < 1; }",
        "class A<1T>1 {1 /** {@link B[]} (x) */ int[2]2 a = {21}2; Map<2K, List<3V>3>2 m = new M<2>2(2\"(\")2; boolean b = x < 1; }1",
    )

    fun `test Groovy`() = assertColours(
        "a.groovy",
        "def f(Map<K, List<V>> x) { [x, \"(a) $d{g(1)}\", '(b)', 1 < 2] } // (c)",
        "def f(1Map<2K, List<3V>3>2 x)1 {1 [2x, \"(a) $d{3g(41)4}3\", '(b)', 1 < 2]2 }1 // (c)",
    )

    fun `test JSON`() = assertColours("a.json", "{\"a[\": [1, {}]}", "{1\"a[\": [21, {3}3]2}1")

    fun `test YAML`() = assertColours(
        "a.yaml", "a: { b: [1, '['] } # (c)\nd: e[1] {f}", "a: {1 b: [21, '[']2 }1 # (c)\nd: e[1] {f}",
    )

    fun `test TOML headers are not nesting`() = assertColours(
        "a.toml",
        "[a]\nb = { c = [1, \"[\"] } # [x]\n[[d.e]]\nf = [[1]]",
        "[1a]1\nb = {1 c = [21, \"[\"]2 }1 # [x]\n[[1d.e]]1\nf = [1[21]2]1",
    )

    fun `test XML`() = assertColours(
        "a.xml",
        "<?xml version=\"1.0\"?>\n<a x=\"(1)\"><b/><!-- <c> --><d>{e}</d></a>",
        "<?xml version=\"1.0\"?>\n<1a1 x=\"(1)\">1<2b2/>2<!-- <c> --><2d2>2{e}</2d2>2</1a1>1",
    )

    fun `test HTML void elements do not nest what follows`() = assertColours(
        "a.html",
        "<html><body><br><p>x</p></body></html>",
        "<1html1>1<2body2>2<3br3>3<3p3>3x</3p3>3</2body2>2</1html1>1",
    )

    fun `test CSS and scripts inside HTML are out of scope`() = assertColours(
        "a.html", "<style>a { b: c(1) }</style>", "<1style1>1a { b: c(1) }</1style1>1",
    )

    fun `test a language out of scope is left alone`() {
        open("a.properties", "a=(1)")
        assertEquals("a=(1)", coloured())
        assertEmpty(guides())
    }

    fun `test JSON injected into a Kotlin string counts as string content`() = assertColours(
        "a.kt",
        "// language=JSON\nval x = \"\"\"{\"a\": [1]}\"\"\"",
        "// language=JSON\nval x = \"\"\"{\"a\": [1]}\"\"\"",
    )
}
