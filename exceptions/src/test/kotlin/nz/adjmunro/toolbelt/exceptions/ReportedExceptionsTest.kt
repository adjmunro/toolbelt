package nz.adjmunro.toolbelt.exceptions

/** Which code throws, and what counts as handling it, when no lambda is involved. */
class ReportedExceptionsTest : CheckedExceptionsTestCase() {
    fun `test a call to a function with Throws`() = check("fun f() { <w>io</w>() }")

    fun `test catching the exception or a superclass handles it`() = check(
        """
        import java.io.*
        fun f() {
            try { io() } catch (e: IOException) {}
            try { io() } catch (e: Exception) {}
        }
        """,
    )

    fun `test catching a subclass does not handle it`() = check(
        """
        import java.io.*
        fun f() { try { <w>io</w>() } catch (e: FileNotFoundException) {} }
        """,
    )

    fun `test catch and finally blocks are outside their own try`() = check(
        """
        import java.io.*
        fun f() { try { } catch (e: IOException) { <w>io</w>() } finally { <w>io</w>() } }
        """,
    )

    fun `test declaring the exception or a superclass handles it`() = check(
        """
        import java.io.*
        @Throws(IOException::class) fun f() { io() }
        @Throws(exceptionClasses = [Exception::class]) fun g() { io() }
        @Throws(FileNotFoundException::class) fun h() { <w>io</w>() }
        """,
    )

    fun `test throw`() = check(
        """
        import java.io.*
        fun f() { <w>throw IOException()</w> }
        """,
    )

    fun `test the static type of what is thrown`() = check(
        """
        import java.io.*
        @Throws(IOException::class) fun a(e: IOException?) { throw e!! }
        @Throws(IOException::class) fun b(e: IOException?) { throw e ?: FileNotFoundException() }
        @Throws(IOException::class) fun c(b: Boolean) { throw if (b) EOFException() else { FileNotFoundException() } }
        fun d(e: IOException?) { throw (e ?: IllegalStateException()) }
        fun e(e: Exception) { throw when (e) { is IOException -> IllegalStateException(e); else -> AssertionError() } }
        """.replace("throw (e ?: IllegalStateException())", "<w>throw (e ?: IllegalStateException())</w>"),
    )

    fun `test a value that is only known to be an Exception is left alone`() = check(
        """
        fun a() { runCatching { 1 }.getOrElse { throw it } }
        fun b(e: Exception?) { throw e!! }
        fun c() { <w>throw Exception()</w> }
        fun d() { <w>throw java.lang.Exception()</w> }
        """,
    )

    fun `test rethrowing only cancellation`() = check(
        """
        import java.util.concurrent.*
        fun a(c: Callable<Int>) { try { c.call(); io() } catch (e: Exception) { if (e is CancellationException) throw e } }
        """,
    )

    fun `test errors and runtime exceptions are not checked`() = check(
        """
        interface Marker
        class ApiError : Marker, RuntimeException()
        fun a() { throw AssertionError() }
        fun b() { throw NotImplementedError() }
        fun c() { TODO() }
        fun d() { throw ApiError() }
        """,
    )

    fun `test a generic Java throws clause means the type it is called with`() = check(
        """
        import java.io.*
        import java.util.*
        fun a(o: Optional<String>) { o.orElseThrow { IllegalStateException() } }
        fun b(o: Optional<String>) { o.<w>orElseThrow</w> { IOException() } }
        """,
    )

    fun `test a type parameter is left alone`() = check(
        """
        fun <T : Exception> f(t: T) { try { throw t } catch (e: Exception) {} }
        fun <T : Exception> g(t: T) { throw t }
        """,
    )

    fun `test an override may throw what the base declares`() = check(
        """
        import java.io.*
        class A : InputStream() { override fun read(): Int = io() }
        class B : Runnable { override fun run() { <w>io</w>() } }
        """,
    )

    fun `test a property override may throw what the base declares`() = check(
        """
        import java.io.*
        interface Base { @get:Throws(IOException::class) val size: Int; val other: Int }
        class A : Base { override val size get() = io(); override val other get() = <w>io</w>() }
        """,
    )

    fun `test compiled Kotlin libraries`() = check(
        """
        import java.nio.file.Path
        import kotlin.io.path.*
        import okio.source
        fun a(call: okhttp3.Call) { call.<w>execute</w>() }
        fun b(source: okio.BufferedSource) { source.<w>readUtf8</w>() }
        fun c(path: Path) { path.<w>readText</w>(); path.<w>createDirectories</w>(); path.exists() }
        fun d(file: java.io.File) { file.<w>source</w>(); file.readText() }
        """,
    )

    fun `test Java getters and setters used as properties`() {
        myFixture.addFileToProject(
            "Bean.java",
            "public class Bean { public int getThing() { return 1; } public void setThing(int i) throws java.io.IOException {} }",
        )
        check(
            """
            fun a(c: java.net.URLConnection) { c.<w>inputStream</w> }
            fun b(bean: Bean) { bean.<w>thing</w> = 1 }
            fun c(bean: Bean) { bean.thing }
            fun d(bean: Bean) { bean.<w>thing</w> += 1 }
            fun e(bean: Bean) { bean.<w>thing</w>++ }
            """,
        )
    }

    fun `test a name that is read and written lists each exception once`() {
        myFixture.addFileToProject(
            "Bean.java",
            """
            import java.io.*;
            public class Bean {
                public int getThing() throws IOException { return 1; }
                public void setThing(int i) throws IOException, java.sql.SQLException {}
            }
            """.trimIndent(),
        )
        assertEquals(listOf("Unhandled IOException, SQLException"), messages("fun a(b: Bean) { b.thing++ }"))
    }

    fun `test Kotlin accessors`() = check(
        """
        import java.io.*
        @get:Throws(IOException::class) val a: Int get() = 1
        var b: Int
            get() = 1
            @Throws(IOException::class) set(value) {}
        fun f() { <w>a</w>; b; <w>b</w> = 2 }
        val c: Int get() = <w>io</w>()
        """,
    )

    fun `test constructors and initialisers`() = check(
        """
        import java.io.*
        class A { val s = <w>FileInputStream</w>("x") }
        class B @Throws(IOException::class) constructor() { val s = FileInputStream("x"); init { io() } }
        class C { init { <w>io</w>() } }
        class D @Throws(IOException::class) constructor() : FileInputStream("x")
        class E : <w>FileInputStream</w>("x")
        class F { val s = io(); @Throws(IOException::class) constructor(); @Throws(IOException::class) constructor(x: Int) }
        class G { val s = <w>io</w>(); @Throws(IOException::class) constructor(); constructor(x: Int) }
        class H { val s = io(); @Throws(IOException::class) constructor(); @Throws(IOException::class) constructor(x: Int) : this() }
        class I : FileInputStream { constructor() : <w>super</w>("x") }
        class J : FileInputStream { @Throws(IOException::class) constructor() : super("x") }
        object K { val s = <w>io</w>() }
        val top = <w>io</w>()
        enum class L(x: Int) { ONE(<w>io</w>()) }
        """,
    )

    fun `test an object expression is created on the spot but its functions are not called there`() = check(
        """
        import java.io.*
        fun post(r: Runnable) {}
        fun f() {
            try { object { val s = io() } } catch (e: IOException) {}
            try { post(object : Runnable { override fun run() { <w>io</w>() } }) } catch (e: IOException) {}
        }
        """,
    )

    fun `test operators and other calls without brackets`() = check(
        """
        import java.io.*
        import kotlin.reflect.KProperty
        class A {
            @Throws(IOException::class) operator fun plus(other: A) = this
            @Throws(IOException::class) operator fun get(i: Int) = 1
            @Throws(IOException::class) operator fun set(i: Int, v: Int) {}
            @Throws(IOException::class) operator fun iterator(): Iterator<Int> = emptyList<Int>().iterator()
            @Throws(IOException::class) operator fun component1() = 1
            @Throws(IOException::class) operator fun getValue(t: Any?, p: KProperty<*>) = 1
            @Throws(IOException::class) operator fun contains(i: Int) = true
            @Throws(IOException::class) operator fun not() = true
            @Throws(IOException::class) infix fun with(other: A) = this
        }
        fun plus(a: A) { a <w>+</w> a }
        fun plusAssign(a: A) { var b = a; b <w>+=</w> a }
        fun get(a: A) { <w>a[0]</w> }
        fun set(a: A) { <w>a[0]</w> = 1 }
        fun change(a: A) { a[0] <w>+=</w> 1 }
        fun loop(a: A) { for (x in <w>a</w>) {} }
        fun destructure(a: A) { val (<w>x</w>) = a }
        fun delegate(a: A) { val v by <w>a</w> }
        class Member(a: A) { val v by <w>a</w> }
        class Declared(a: A) { @get:Throws(IOException::class) val v by a }
        fun contains(a: A) { 1 <w>in</w> a }
        fun whenIn(a: A) { when (1) { <w>in</w> a -> {} } }
        fun not(a: A) { <w>!</w>a }
        fun infix(a: A) { a <w>with</w> a }
        """,
    )

    fun `test rethrowing the caught exception adds nothing new`() = check(
        """
        import java.io.*
        @Throws(IOException::class) fun a() { try { io() } catch (e: Throwable) { println(e); throw e } }
        fun b() { try { io() } catch (e: Throwable) { <w>throw e</w> } }
        fun c() { try { println() } catch (e: Throwable) { throw e } }
        fun d() { try { io() } catch (e: FileNotFoundException) { throw e } catch (e: IOException) {} }
        @Throws(IOException::class) fun e() { try { io(); sql() } catch (e: Exception) { if (e is IOException) throw e } }
        @Throws(IOException::class) fun f() { throw FileNotFoundException().apply { } }
        """,
    )

    fun `test cancellation is never reported`() {
        val code = """
            import java.io.*
            import kotlin.coroutines.cancellation.CancellationException
            @Throws(CancellationException::class) fun stop() {}
            fun a() { throw CancellationException("") }
            fun b() { stop() }
            fun c() { throw kotlinx.coroutines.CancellationException("") }
        """
        check(code)
        ExceptionsSettings.getInstance().unchecked = UncheckedMode.DECLARED_OR_THROWN
        check(code)
    }

    fun `test the unchecked setting`() {
        val declared = "@get:Throws(IllegalStateException::class) val token: Int get() = 1\n"
        check("$declared fun f() { token }\nfun g() { throw IllegalStateException() }".trimIndent())
        ExceptionsSettings.getInstance().unchecked = UncheckedMode.DECLARED
        check("$declared fun f() { <w>token</w> }\nfun g() { throw IllegalStateException() }".trimIndent())
        ExceptionsSettings.getInstance().unchecked = UncheckedMode.DECLARED_OR_THROWN
        check("$declared fun f() { <w>token</w> }\nfun g() { <w>throw IllegalStateException()</w> }".trimIndent())
    }

    fun `test one warning lists every exception`() {
        val code = """
            import java.io.*
            @Throws(IOException::class, java.sql.SQLException::class) fun both() {}
            fun f() { both() }
        """
        assertEquals(listOf("Unhandled IOException, SQLException"), messages(code))
    }

    fun `test code nobody can call is skipped`() = check(
        """
        @Deprecated("", level = DeprecationLevel.ERROR) fun a() { io() }
        @Deprecated("", level = DeprecationLevel.HIDDEN) fun b() { io() }
        @Deprecated("") fun c() { <w>io</w>() }
        """,
    )

    fun `test unresolved exceptions are left alone`() {
        // The class behind the clause is missing, as with a library whose own dependency isn't there.
        myFixture.addFileToProject("Broken.java", "public class Broken { public static void run() throws gone.Missing {} }")
        check("fun f() { Broken.run() }")
    }
}
