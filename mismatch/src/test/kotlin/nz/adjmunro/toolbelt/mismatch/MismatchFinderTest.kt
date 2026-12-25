package nz.adjmunro.toolbelt.mismatch

import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressManager
import com.intellij.testFramework.LoggedErrorProcessor
import org.jetbrains.kotlin.psi.KtFile
import kotlin.random.Random

/** What happens when reading an error fails, or is no longer wanted. */
class MismatchFinderTest : MismatchTestCase() {
    fun `test an error that can't be read costs only its own hint, and is logged once`() {
        open("val a: Int = \"a\"\nval b: Int = \"b\"\n")
        val logged = mutableListOf<Throwable?>()
        val processor = object : LoggedErrorProcessor() {
            override fun processError(category: String, message: String, details: Array<out String>, t: Throwable?): Set<Action> {
                logged += t
                return Action.NONE
            }
        }
        LoggedErrorProcessor.executeWith<Throwable>(processor) {
            repeat(3) { assertEquals(listOf("b"), findWithBroken { throw IllegalStateException("on purpose") }) }
            repeat(3) { assertEquals(listOf("b"), findWithBroken { throw NoClassDefFoundError("on purpose") }) }
        }
        assertEquals(listOf("IllegalStateException", "NoClassDefFoundError"), logged.map { it?.javaClass?.simpleName })
    }

    fun `test cancelling is not mistaken for a failure`() {
        open("val a: Int = \"a\"\nval b: Int = \"b\"\n")
        assertCancelled { findWithBroken { throw ProcessCanceledException() } }
    }

    fun `test the comparison of two types can be cancelled`() {
        val int = ClassNode(ClassName("kotlin", "Int"))
        val string = ClassNode(ClassName("kotlin", "String"))
        ProgressManager.getInstance().runProcess(
            {
                assertNotNull(diffTypes(int, string))
                ProgressManager.getInstance().progressIndicator.cancel()
                assertCancelled { diffTypes(int, string) }
            },
            EmptyProgressIndicator(),
        )
    }

    /** A failure would be logged, and a logged error fails the test. */
    fun `test half-written code does no harm`() {
        val source = """
            typealias Callback<T> = (T) -> Unit
            open class Base<T : Comparable<T>> { open fun f(x: T): List<T> = listOf(x); open var p: T? = null }
            class Derived : Base<String>() { override fun f(x: String): List<Int> = listOf(1); override var p: Int? = 1 }
            fun <T> g(x: T, call: Callback<List<T>>): Map<String, T> where T : Any { call(listOf(x)); return mapOf(1 to x) }
            suspend fun h(a: suspend (Int) -> Unit): Int { a("x"); val (q: Int, r: String) = "a" to 1; return r }
            fun i(x: MutableList<out Number>) { for (z: String in x) { val w: Int = z }; for ((a: Int) in listOf("" to 1)) {} }
            val j: Int by lazy { "a" }
            fun k(x: Any?): String = when (x) { is Int -> x; is List<*> -> x.first(); null -> null; else -> try { 1 } catch (e: Exception) { e } }
            enum class E(val n: Int) { A("x"), B(null); fun m(): E = "A" }
        """.trimIndent()
        val tokens = Regex("\\w+|[^\\w\\s]|\\s+").findAll(source).map { it.value }.toList()
        val extra = listOf("<", ">", "(", ")", "{", "}", "?", ":", "in ", "*", "fun ", "val ", "@", "::")
        // A fixed seed, so that a failure happens again.
        val random = Random(42)
        var found = 0
        repeat(100) {
            val damaged = tokens.toMutableList()
            repeat(random.nextInt(1, 5)) {
                val at = random.nextInt(damaged.size - 5)
                if (random.nextBoolean()) damaged.add(at, extra.random(random)) else repeat(random.nextInt(1, 6)) { damaged.removeAt(at) }
            }
            myFixture.configureByText("broken.kt", damaged.joinToString(""))
            runReadActionBlocking {
                val mismatches = MismatchFinder.find(myFixture.file as KtFile)
                val hints = LineHint.of(mismatches, myFixture.editor.document, MismatchSettings.Data(maxLength = 30))
                for (hint in hints) assertTrue(hint.segments.plainText, hint.segments.plainText.length in 1..30)
                found += hints.size
            }
        }
        assertTrue("only $found hints, so this tested little", found > 300)
    }

    /** The names of the variables whose errors were found, with [fail] run for the error on `a`. */
    private fun findWithBroken(fail: () -> Nothing): List<String> = runReadActionBlocking {
        MismatchFinder.find(myFixture.file as KtFile) { diagnostic ->
            if (diagnostic.psi.textOffset < myFixture.file.text.indexOf("val b")) fail()
            val int = Projection(ClassNode(ClassName("kotlin", "Int")))
            listOf(Mismatch(diagnostic.psi.textRange, 0, "b", Different(int, Star), "", ""))
        }.map { it.label }
    }

    private fun assertCancelled(action: () -> Unit) {
        try {
            action()
        } catch (_: ProcessCanceledException) {
            return
        }
        fail("not cancelled")
    }
}
