package dev.toolbelt.exceptions

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.psi.PsiDocumentManager

/** What happens to an exception thrown inside a lambda. */
class LambdaTest : CheckedExceptionsTestCase() {
    /** Each [call] runs its lambda on the spot, so a `try` or `@Throws` around it handles the exception. */
    private fun checkInPlace(call: String, suspend: Boolean = false) {
        val fn = if (suspend) "suspend fun" else "fun"
        check(
            """
            $IMPORTS
            $fn a(list: List<Int>, lock: Lock, stream: InputStream) { ${call.replace("io()", "<w>io</w>()")} }
            $fn b(list: List<Int>, lock: Lock, stream: InputStream) { try { $call } catch (e: IOException) {} }
            @Throws(IOException::class) $fn c(list: List<Int>, lock: Lock, stream: InputStream) { $call }
            """,
        )
        assertContainsElements(fixNames("$IMPORTS\n$fn a(list: List<Int>, lock: Lock, stream: InputStream) { $call }"), "Add @Throws(IOException::class) to 'a'")
    }

    fun `test contracts of compiled functions`() {
        checkInPlace("withContext(Dispatchers.IO) { io() }", suspend = true)
        checkInPlace("coroutineScope { io() }", suspend = true)
        checkInPlace("withTimeout(1) { io() }", suspend = true)
        checkInPlace("lock.withLock { io() }")
        checkInPlace("synchronized(lock) { io() }")
    }

    fun `test runBlocking, which declares InterruptedException itself`() = check(
        """
        import java.io.*
        import kotlinx.coroutines.*
        fun a() { <w>runBlocking</w> { <w>io</w>() } }
        @Throws(IOException::class, InterruptedException::class) fun b() { runBlocking { io() } }
        fun c() { try { runBlocking { launch { io() } } } catch (e: IOException) {} catch (e: InterruptedException) {} }
        """,
    )

    fun `test inline functions`() {
        checkInPlace("list.map { io() }")
        checkInPlace("list.groupBy { io() }")
        checkInPlace("list.forEach loop@{ io() }")
        checkInPlace("list.forEach(fun(x: Int) { io() })")
        checkInPlace("Array(1) { io() }")
        checkInPlace("IntArray(1) { io() }")
    }

    fun `test functions known to run their lambda`() {
        checkInPlace("suspendCancellableCoroutine<Int> { io() }", suspend = true)
        checkInPlace("runInterruptible { io() }", suspend = true)
        checkInPlace("withTimeoutOrNull(1) { io() }", suspend = true)
    }

    fun `test use also closes the resource`() = check(
        """
        import java.io.*
        fun a(s: StringReader) { s.use { <w>io</w>() } }
        @Throws(IOException::class) fun b(s: StringReader) { s.use { io() } }
        """,
    )

    fun `test functions that catch everything`() = check(
        """
        import kotlin.test.*
        fun a(r: Result<Int>) {
            runCatching { io() }
            1.runCatching { io() }
            r.mapCatching { io() }
            r.recoverCatching { io() }
            runCatching(::io)
            assertFails { io() }
            assertFailsWith<java.io.IOException> { io() }
            org.junit.Assert.assertThrows(java.io.IOException::class.java) { io() }
        }
        """,
    )

    fun `test function references`() = check(
        """
        import java.io.*
        @Throws(IOException::class) fun parse(i: Int) = i
        private fun quiet(i: Int) = parse(i)
        fun a() { listOf(1).map(::<w>parse</w>) }
        fun b() { try { listOf(1).map(::parse) } catch (e: IOException) {} }
        fun c() { val f = ::parse }
        fun d() { listOf(1).map(::<w>quiet</w>) }
        """,
    )

    fun `test a project function that calls its lambda`() {
        myFixture.addFileToProject(
            "helpers.kt",
            """
            import java.io.*
            inline fun <T> timed(b: () -> T): T = b()
            fun plain(b: () -> Unit) { b() }
            fun nullable(b: (() -> Unit)?) { if (b != null) b(); b?.invoke() }
            fun receiver(b: StringBuilder.() -> Unit) { StringBuilder().b() }
            fun chained(b: () -> Unit) = plain { synchronized("") { timed(b) } }
            """.trimIndent(),
        )
        for (name in listOf("timed", "plain", "nullable", "receiver", "chained")) {
            check(
                """
                import java.io.*
                @Throws(IOException::class) fun a() { $name { io() } }
                fun b() { $name { <w>io</w>() } }
                """,
            )
            assertContainsElements(fixNames("fun b() { $name { io() } }"), "Add @Throws(IOException::class) to 'b'")
        }
    }

    fun `test a project function that catches`() {
        myFixture.addFileToProject(
            "helpers.kt",
            """
            import java.io.*
            fun safe(b: () -> Unit) { try { b() } catch (e: IOException) {} }
            fun outer(b: () -> Unit) { safe { b() } }
            fun catching(b: () -> Unit) { runCatching { b() } }
            inline fun inlined(b: () -> Unit) { try { b() } catch (_: IOException) {} }
            fun halfSafe(b: () -> Unit) { try { b() } catch (e: IOException) {}; b() }
            fun rethrowing(b: () -> Unit) { try { b() } catch (e: IOException) { println(e); throw e } }
            """.trimIndent(),
        )
        check(
            """
            fun a() { safe { io() } }
            fun b() { safe { <w>sql</w>() } }
            fun c() { outer { io() } }
            fun d() { catching { io(); sql() } }
            fun g() { inlined { io() } }
            fun e() { halfSafe { <w>io</w>() } }
            fun f() { rethrowing { <w>io</w>() } }
            """,
        )
    }

    fun `test editing a project function updates the files that call it`() {
        val helper = myFixture.addFileToProject("helpers.kt", "fun helper(b: () -> Unit) { b() }")
        open("fun f() { helper { io() } }")
        assertSize(1, warnings())
        WriteCommandAction.runWriteCommandAction(project) {
            val documents = PsiDocumentManager.getInstance(project)
            val document = documents.getDocument(helper.containingFile)!!
            document.setText("fun helper(b: () -> Unit) { try { b() } catch (e: java.io.IOException) {} }")
            documents.commitDocument(document)
        }
        assertEmpty(warnings())
    }

    fun `test other things with the same name as the lambda`() {
        myFixture.addFileToProject(
            "names.kt",
            """
            import java.io.*
            class Box(val b: () -> Unit)
            fun member(x: Box, b: () -> Unit) { println(x.b); try { b() } catch (e: IOException) {} }
            fun shadowed(b: () -> Unit) {
                try { b() } catch (e: IOException) {}
                listOf({}).forEach { b -> b() }
            }
            """.trimIndent(),
        )
        check(
            """
            fun a(x: Box) { member(x) { io() } }
            fun b() { shadowed { io() } }
            fun c() { shadowed { <w>sql</w>() } }
            """,
        )
    }

    fun `test project functions that call themselves or each other`() {
        myFixture.addFileToProject(
            "circles.kt",
            """
            import java.io.*
            class Node(val children: List<Node>)
            fun Node.walk(action: (Node) -> Unit) { action(this); children.forEach { it.walk { n -> action(n) } } }
            fun Node.walkSafely(action: (Node) -> Unit) {
                try { action(this) } catch (e: IOException) {}
                children.forEach { it.walkSafely { n -> action(n) } }
            }
            fun retry(times: Int, b: () -> Unit) {
                try { b() } catch (e: IOException) { if (times > 0) retry(times - 1, b) }
            }
            fun retryWrapped(times: Int, b: () -> Unit) {
                try { b() } catch (e: IOException) { if (times > 0) retryWrapped(times - 1) { b() } }
            }
            fun ping(times: Int, f: () -> Unit) { f(); if (times > 0) pong(times - 1) { f() } }
            fun pong(times: Int, g: () -> Unit) { try { g() } catch (e: IOException) {}; if (times > 0) ping(times - 1) { g() } }
            fun forever(f: () -> Unit) { andEver { f() } }
            fun andEver(g: () -> Unit) { forever { g() } }
            """.trimIndent(),
        )
        check(
            """
            fun a(n: Node) { n.walk { <w>io</w>() } }
            fun b(n: Node) { n.walkSafely { io(); <w>sql</w>() } }
            fun c() { retry(3) { io(); <w>sql</w>() } }
            fun d() { retryWrapped(3) { io(); <w>sql</w>() } }
            fun e() { ping(3) { <w>io</w>() } }
            fun f() { pong(3) { <w>io</w>() } }
            fun neverRuns() { forever { io() } }
            """,
        )
    }

    fun `test project functions are read three deep`() {
        myFixture.addFileToProject(
            "deep.kt",
            """
            fun one(b: () -> Unit) { try { b() } catch (e: java.io.IOException) {} }
            fun two(b: () -> Unit) { one { b() } }
            fun three(b: () -> Unit) { two { b() } }
            fun four(b: () -> Unit) { three { b() } }
            """.trimIndent(),
        )
        check("fun a() { three { io() } }\nfun b() { four { <w>io</w>() } }")
    }

    fun `test a try around an object does not cover its getters`() {
        myFixture.addFileToProject(
            "objects.kt",
            """
            import java.io.*
            fun getter(b: () -> Int): Any = try { object { val x get() = b() } } catch (e: IOException) { 0 }
            """.trimIndent(),
        )
        check("fun a() { getter { <w>io</w>() } }")
    }

    fun `test a project function that starts a coroutine`() {
        myFixture.addFileToProject(
            "tasks.kt",
            """
            import java.io.*
            import kotlinx.coroutines.*
            fun CoroutineScope.task(b: suspend () -> Unit) = launch { b() }
            fun CoroutineScope.passOn(b: suspend CoroutineScope.() -> Unit) = launch(block = b)
            fun CoroutineScope.safeTask(b: suspend () -> Unit) = launch { showErrors { b() } }
            suspend fun showErrors(b: suspend () -> Unit) {
                try { b() } catch (e: Exception) { if (e is CancellationException) throw e; println(e) }
            }
            suspend fun joined(b: suspend () -> Unit) = coroutineScope { try { launch { b() } } catch (e: IOException) {} }
            """.trimIndent(),
        )
        check(
            """
            import java.io.*
            import kotlinx.coroutines.*
            fun a(scope: CoroutineScope) { try { scope.task { <w>io</w>() } } catch (e: IOException) {} }
            fun b(scope: CoroutineScope) { try { scope.passOn { <w>io</w>() } } catch (e: IOException) {} }
            fun c(scope: CoroutineScope) { scope.safeTask { io() } }
            suspend fun d() { joined { <w>io</w>() } }
            suspend fun e() { try { joined { io() } } catch (e: IOException) {} }
            """,
        )
    }

    fun `test a lambda passed to something unresolved is left alone`() {
        open("fun f() { missing { io() } }")
        assertEmpty(runInspection())
        open("fun f() { io(); missing { io() } }")
        assertSize(1, runInspection())
    }

    fun `test an overridable function may do anything with its lambda`() = check(
        """
        import java.io.*
        open class A { open fun safe(b: () -> Unit) { try { b() } catch (e: IOException) {} } }
        fun a(x: A) { x.safe { <w>io</w>() } }
        """,
    )

    fun `test a lambda kept for later is given the benefit of the doubt`() {
        val later = "var saved: () -> Unit = {}\nfun later(b: () -> Unit) { saved = b }\n"
        check(
            """
            import java.io.*
            var saved: () -> Unit = {}
            fun later(b: () -> Unit) { saved = b }
            fun a() { later { <w>io</w>() } }
            @Throws(IOException::class) fun b() { later { io() } }
            fun c() { try { later { io() } } catch (e: IOException) {} }
            fun d() { val f = { <w>io</w>() } }
            """,
        )
        assertEquals(
            listOf("Surround with try/catch", "Ignore IOException in this project", "Lambda of 'later' handles exceptions", "Lambda of 'later' runs in place"),
            fixNames("${later}fun a() { later { io() } }"),
        )
    }

    fun `test a functional interface whose method declares the exception`() = check(
        """
        import java.util.concurrent.*
        fun a(e: ExecutorService) { e.submit(Callable { io() }) }
        fun b(e: ExecutorService) { e.submit(Runnable { <w>io</w>() }) }
        fun interface Task { @Throws(java.io.IOException::class) fun run() }
        fun c(t: Task) {}
        fun d() { c { io() }; c(::io) }
        """,
    )

    fun `test creating a functional interface throws nothing`() = check(
        """
        import okhttp3.Interceptor
        fun a() = Interceptor { chain -> chain.proceed(chain.request()) }
        """,
    )

    fun `test another thread is out of reach`() = check(
        """
        import java.io.*
        import java.util.concurrent.*
        import kotlin.concurrent.thread
        fun a(e: ExecutorService, p: ThreadPoolExecutor) {
            try {
                e.execute { <w>io</w>() }
                p.execute { <w>io</w>() }
                thread { <w>io</w>() }
                Thread { <w>io</w>() }.start()
            } catch (e: IOException) {}
        }
        """,
    )

    fun `test launch fails its scope, not the code around it`() = check(
        """
        import java.io.*
        import kotlinx.coroutines.*
        @Throws(IOException::class) fun a(scope: CoroutineScope) { scope.launch { <w>io</w>() } }
        @Throws(IOException::class) suspend fun b() { supervisorScope { launch { <w>io</w>() } } }
        suspend fun c() { try { coroutineScope { launch { io() } } } catch (e: IOException) {} }
        suspend fun d() { coroutineScope { try { launch { <w>io</w>() } } catch (e: IOException) {} } }
        suspend fun e() { try { coroutineScope { launch { launch { io() } } } } catch (e: IOException) {} }
        fun f(scope: CoroutineScope) { try { with(scope) { launch { <w>io</w>() } } } catch (e: IOException) {} }
        suspend fun g() { try { coroutineScope { this.launch { io() } } } catch (e: IOException) {} }
        fun h(scope: CoroutineScope, handler: CoroutineExceptionHandler) { scope.launch(Dispatchers.IO + handler) { io() } }
        """,
    )

    fun `test async is reported only where its scope fails`() = check(
        """
        import java.io.*
        import kotlinx.coroutines.*
        suspend fun a() { coroutineScope { async { <w>io</w>() } } }
        suspend fun b() { supervisorScope { async { io() } } }
        fun c(scope: CoroutineScope) { scope.async { io() } }
        """,
    )

    fun `test flow operators are silent and collectors are in place`() = check(
        """
        import java.io.*
        import kotlinx.coroutines.flow.*
        fun a() = flow { emit(io()) }.map { io() }.onEach { io() }
        suspend fun b(items: Flow<Int>) { items.collect { <w>io</w>() } }
        suspend fun c(items: Flow<Int>) { try { items.first { io() > 0 } } catch (e: IOException) {} }
        """,
    )

    fun `test a callback of a composable`() {
        myFixture.addFileToProject(
            "compose.kt",
            "package androidx.compose.runtime\n@Target(AnnotationTarget.FUNCTION, AnnotationTarget.TYPE) annotation class Composable",
        )
        myFixture.addFileToProject("button.kt", "import androidx.compose.runtime.*\n@Composable fun Button(onClick: () -> Unit) {}")
        val code = """
            import androidx.compose.runtime.*
            import java.io.*
            @Throws(IOException::class) @Composable fun Screen() { Button(onClick = { <w>io</w>() }) }
        """
        check(code)
        assertDoesntContain(fixNames(code.replace("<w>", "").replace("</w>", "")), "Add @Throws(IOException::class) to 'Screen'")
        assertEquals(
            "neither @Throws nor a try around a composable call",
            listOf("Ignore IOException in this project"),
            fixNames("import androidx.compose.runtime.*\n@Composable fun Text(i: Int) {}\n@Composable fun Screen() { Text(io()) }"),
        )
    }

    fun `test a lazy delegate`() {
        val code = "class A { val x by lazy { io() } }"
        check(code.replace("io", "<w>io</w>"))
        assertEquals(
            listOf("Surround with try/catch", "Ignore IOException in this project", "Lambda of 'lazy' handles exceptions", "Lambda of 'lazy' runs in place"),
            fixNames(code),
        )
    }

    private companion object {
        const val IMPORTS = "import java.io.*; import java.util.concurrent.locks.*; import kotlin.concurrent.withLock; import kotlinx.coroutines.*"
    }
}
