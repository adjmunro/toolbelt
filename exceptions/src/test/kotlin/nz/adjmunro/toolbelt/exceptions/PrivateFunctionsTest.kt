package nz.adjmunro.toolbelt.exceptions

import com.intellij.openapi.application.ReadAction
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.util.concurrency.AppExecutorUtil
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.psi.KtFile

/** Private and local functions don't need `@Throws`. Their callers get the warning. */
class PrivateFunctionsTest : CheckedExceptionsTestCase() {
    fun `test the caller of a private function gets the warning`() = check(
        """
        import java.io.*
        private fun header() = io()
        fun a() { <w>header</w>() }
        @Throws(IOException::class) fun b() { header() }
        fun c() { try { header() } catch (e: IOException) {} }
        """,
    )

    fun `test functions that call each other`() = check(
        """
        private fun a() { a(); b() }
        private fun b() { a(); c() }
        private fun c() { io() }
        fun d() { <w>a</w>() }
        """,
    )

    fun `test a private function that handles its exceptions`() = check(
        """
        import java.io.*
        private fun a() { try { io(); sql() } catch (e: IOException) {} }
        @Throws(java.sql.SQLException::class) fun b() { a() }
        """,
    )

    fun `test a default value only throws when it is used`() = check(
        """
        import java.io.*
        private fun sum(x: Int = io(), y: Int = 1) = x + y
        private fun both(x: Int = io()) = sql() + x
        fun a() { sum(1); sum(x = 1, y = 2); <w>sum</w>(); <w>sum</w>(y = 1) }
        fun b() { try { both(1) } catch (e: java.sql.SQLException) {}; try { <w>both</w>() } catch (e: java.sql.SQLException) {} }
        fun c() {
            fun local(x: Int = io()) = x
            local(1)
            <w>local</w>()
        }
        fun d(x: Int = <w>io</w>()) = x
        """,
    )

    fun `test Throws on a private function is taken at its word`() = check(
        """
        import java.io.*
        @Throws(IOException::class) private fun a() { io(); <w>sql</w>() }
        @Throws(IOException::class) fun b() { a() }
        """,
    )

    fun `test local functions`() = check(
        """
        import java.io.*
        fun f() {
            fun inner() = io()
            try { inner() } catch (e: IOException) {}
            <w>inner</w>()
        }
        """,
    )

    fun `test private accessors and delegates`() = check(
        """
        import java.io.*
        import kotlin.reflect.KProperty
        class D { @Throws(IOException::class) operator fun getValue(t: Any?, p: KProperty<*>) = 1 }
        class A {
            private val x: Int get() = io()
            private val y by D()
            fun f() { <w>x</w>; <w>y</w> }
        }
        """,
    )

    fun `test a rethrow inside a private function`() = check(
        """
        import java.io.*
        private fun a() { try { b() } catch (e: Exception) { throw e } }
        private fun b() { io() }
        @Throws(IOException::class) fun c() { a() }
        fun d() { <w>a</w>() }
        """,
    )

    fun `test the message says where the exception comes from`() {
        val header = "private fun header() = io()\nprivate fun outer() = header()\n"
        assertEquals(listOf("Unhandled IOException from io() in header()"), messages("${header}fun f() { header() }"))
        assertEquals(listOf("Unhandled IOException from io() in header()"), messages("${header}fun f() { outer() }"))
        val thrower = "private fun fail() { throw java.io.IOException() }\n"
        assertEquals(listOf("Unhandled IOException thrown in fail()"), messages("${thrower}fun f() { fail() }"))
    }

    fun `test public functions are not inferred`() = check("fun a() { <w>io</w>() }\nfun b() { a() }")

    fun `test a doubtful lambda in a private function is reported there`() = check(
        """
        private fun a() { lazy { <w>io</w>() } }
        fun b() { a() }
        """,
    )

    fun `test one pass follows private functions that are declared before their callers`() {
        val chain = (1..50).joinToString("\n") { "private fun f$it() { f${it - 1}() }" }
        open("private fun f0() { io() }\n$chain\nfun top() { f50() }")
        val file = myFixture.file as KtFile
        val run = ReadAction.nonBlocking<Pair<Int, Int>> {
            analyze(file) {
                val filter = ExceptionFilter(UncheckedMode.NEVER, IgnoreList(emptyList()))
                val flow = ExceptionFlow(file, filter, LambdaRules(project))
                flow.findUnhandled().size to flow.passes
            }
        }
        val (unhandled, passes) = PlatformTestUtil.waitForFuture(run.submit(AppExecutorUtil.getAppExecutorService()), 60_000)!!
        assertEquals(1, unhandled)
        assertEquals("the second pass finds nothing new", 2, passes)
    }
}
