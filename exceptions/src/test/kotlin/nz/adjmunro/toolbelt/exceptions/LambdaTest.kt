package nz.adjmunro.toolbelt.exceptions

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

    fun `test runBlocking, which declares InterruptedException itself`() {
        IgnoredExceptions.getInstance(project).patterns = emptyList()
        check(
            """
            import java.io.*
            import kotlinx.coroutines.*
            fun a() { <w>runBlocking</w> { <w>io</w>() } }
            @Throws(IOException::class, InterruptedException::class) fun b() { runBlocking { io() } }
            fun c() { try { runBlocking { launch { io() } } } catch (e: IOException) {} catch (e: InterruptedException) {} }
            """,
        )
    }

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

    fun `test an overridable function is trusted until something overrides it`() {
        val helpers = myFixture.addFileToProject(
            "helpers.kt",
            """
            import java.io.*
            interface SafeApi {
                fun <T> safe(b: () -> T): T? = try { b() } catch (e: IOException) { null }
                fun plain(b: () -> Unit) { b() }
                fun nobodyKnows(b: () -> Unit)
            }
            open class Base { open fun safe(b: () -> Unit) { try { b() } catch (e: IOException) {} } }
            """.trimIndent(),
        )
        val code = """
            class Repo : SafeApi { fun f() { safe { io(); SQL }; plain { PLAIN }; nobodyKnows { <w>io</w>() } }; override fun nobodyKnows(b: () -> Unit) {} }
            fun a(x: Base) { x.safe { io(); SQL } }
        """
        val repo = code.replace("nobodyKnows { <w>io</w>() }", "(this as SafeApi).nobodyKnows { <w>io</w>() }")
        check(repo.replace("SQL", "<w>sql</w>()").replace("PLAIN", "<w>io</w>()"))
        myFixture.addFileToProject(
            "overrides.kt",
            """
            class Loud : SafeApi {
                override fun <T> safe(b: () -> T): T? = b()
                override fun plain(b: () -> Unit) {}
                override fun nobodyKnows(b: () -> Unit) {}
            }
            class LoudBase : Base() { override fun safe(b: () -> Unit) { b() } }
            """.trimIndent(),
        )
        assertTrue(helpers.isValid)
        check(repo.replace("SQL", "sql()").replace("PLAIN", "io()"))
    }

    fun `test functions of the standard library and the JDK that run their lambda`() {
        val calls = listOf(
            "f.forEachLine { io() }",
            "f.useLines { io() }",
            "f.forEachBlock { _, _ -> io() }",
            "java.io.StringReader(\"\").forEachLine { io() }",
            "list.joinToString { io().toString() }",
            "list.sortedBy { io() }",
            "list.chunked(2) { io() }",
            "list.binarySearch { io() }",
            "mutable.removeAll { io() == it }",
            "\"\".replace(Regex(\"\")) { io().toString() }",
            "Regex(\"\").replace(\"\") { io().toString() }",
            "mutable.removeIf { io() == it }",
            "mutable.replaceAll { io() }",
            "java.util.ArrayList(mutable).forEach(java.util.function.Consumer { io() })",
            "java.util.ArrayList(mutable).removeIf { io() == it }",
            "mutable.iterator().forEachRemaining { io() }",
            "map.forEach { _, _ -> io() }",
            "map.computeIfAbsent(1) { io() }",
            "map.computeIfPresent(1) { _, _ -> io() }",
            "map.compute(1) { _, _ -> io() }",
            "map.merge(1, 1) { _, _ -> io() }",
            "map.replaceAll { _, _ -> io() }",
            "java.util.concurrent.ConcurrentHashMap<Int, Int>().computeIfAbsent(1) { io() }",
            "java.util.Optional.of(1).map { io() }",
        )
        for (call in calls) check(
            """
            import java.io.*
            private fun load(f: File, list: List<Int>, mutable: MutableList<Int>, map: MutableMap<Int, Int>) { $call }
            fun a(f: File) { try { load(f, listOf(), mutableListOf(), mutableMapOf()) } catch (e: IOException) {} }
            fun b(f: File) { <w>load</w>(f, listOf(), mutableListOf(), mutableMapOf()) }
            """,
        )
    }

    fun `test functions that run their lambda later stay doubtful`() {
        for (call in listOf("sequenceOf(1).map { <w>io</w>() }", "lazy { <w>io</w>() }", "compareBy<Int> { <w>io</w>() }")) check(
            """
            import java.io.*
            private fun load(): Any = $call
            fun a() { try { load() } catch (e: IOException) {} }
            """,
        )
    }

    fun `test a lambda in a local variable that is only called`() = check(
        """
        import java.io.*
        fun a() { val read = { io() }; try { read() } catch (e: IOException) {} }
        fun b() { val read = { io() }; <w>read</w>(); listOf(1).forEach { <w>read</w>() } }
        fun c() { val read = fun(): Int { return io() }; try { read.invoke() } catch (e: IOException) {}; read.<w>invoke</w>() }
        fun d() { val read: (Int) -> Int = named@{ io() + it }; try { println(read(1)) } catch (e: IOException) {} }
        fun e() { val inner = { io() }; val outer = { inner() }; <w>outer</w>() }
        fun f() { val read = { try { io() } catch (e: IOException) { 0 } }; read() }
        @Throws(IOException::class) fun g() { val read = { io() }; read() }
        private fun h() { val read = { io() }; read() }
        fun i() { <w>h</w>() }
        """,
    )

    fun `test a lambda in a local variable that goes elsewhere`() = check(
        """
        import java.io.*
        var saved: () -> Int = { 1 }
        fun a() { val read = { <w>io</w>() }; saved = read; try { read() } catch (e: IOException) {} }
        fun b(): () -> Int { val read = { <w>io</w>() }; return read }
        fun c() { var read = { <w>io</w>() }; read = { 1 }; read() }
        fun d() { val read = { <w>io</w>() } }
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
        fun b(e: ExecutorService) { e.execute(Runnable { <w>io</w>() }) }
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

    fun `test a Future keeps the exception for whoever asks for the result`() = check(
        """
        import java.util.concurrent.*
        fun a(e: ExecutorService, p: ThreadPoolExecutor) { e.submit { io() }; e.submit(Runnable { io() }); p.submit { io() } }
        fun b() { CompletableFuture.supplyAsync { io() }; CompletableFuture.runAsync { io() } }
        fun c(e: ExecutorService) { try { e.execute(Runnable { <w>io</w>() }) } catch (x: java.io.IOException) {} }
        """,
    )

    fun `test a coroutine scope with an exception handler`() = check(
        """
        import kotlinx.coroutines.*
        class VM(outside: CoroutineScope) {
            private val handler = CoroutineExceptionHandler { _, _ -> }
            private val context = SupervisorJob() + handler
            private val direct = CoroutineScope(SupervisorJob() + Dispatchers.IO + handler)
            private val indirect = CoroutineScope(context + Dispatchers.IO)
            private val later by lazy { CoroutineScope(handler) }
            private val without = CoroutineScope(SupervisorJob())
            private val unknown = outside
            private val a = b
            private val b: CoroutineScope get() = a
            fun a() { direct.launch { io() }; this.direct.launch { io() }; indirect.launch { io() }; later.launch { io() } }
            fun b() { CoroutineScope(Dispatchers.IO + handler).launch { io() }; (without + handler).launch { io() }; without.launch(context) { io() } }
            fun c() { direct.launch { launch { io() }; coroutineScope { launch { io() } } } }
            fun d() { without.launch { <w>io</w>() }; unknown.launch { <w>io</w>() }; a.launch { <w>io</w>() } }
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
