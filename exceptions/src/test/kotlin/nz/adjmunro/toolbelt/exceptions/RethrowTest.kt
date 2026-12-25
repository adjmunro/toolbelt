package nz.adjmunro.toolbelt.exceptions

/** `throw e` in a `catch`, after the code before it has ruled some exceptions out. */
class RethrowTest : CheckedExceptionsTestCase() {
    /** [body] is the `catch` block around a call that throws `IOException`. */
    private fun ruledOut(vararg bodies: String) = bodies.forEach(::checkBody)

    private fun mayBeRethrown(vararg bodies: String) = bodies.forEach { checkBody(it.replace(Regex("throw e\\b"), "<w>throw e</w>")) }

    private fun checkBody(body: String) = check(
        """
        import java.io.*
        import java.sql.SQLException
        import kotlin.system.exitProcess
        interface Retryable
        class RetryableIO : IOException(), Retryable
        fun f(retry: Boolean): Any? {
            while (true) {
                try { return io() } catch (e: Exception) { $body }
            }
            return 0
        }
        """,
    )

    fun `test the exception is ruled out by a when`() = ruledOut(
        "when (e) { is IOException -> 0; else -> throw e }",
        "return when (e) { is SQLException, is IOException -> 0; else -> throw e }",
        "when (e) { is IOException -> 0; is SQLException -> throw e; else -> throw e }",
        "when (e) { !is IOException -> throw e; else -> 0 }",
        "when { e is IOException -> 0; else -> throw e }",
        "when (val x = e) { is IOException -> println(x); else -> throw e }",
        "when (e) { is IOException -> return 0; else -> {} }; throw e",
        "when (e) { is SQLException, is InterruptedException -> throw e; else -> 0 }",
    )

    fun `test the exception is ruled out by an if`() = ruledOut(
        "if (e is IOException) return 0 else throw e",
        "if (e !is IOException) throw e",
        "if (e !is IOException) { println(e); throw e }",
        "if (e is SQLException) println(e) else if (e is IOException) return 0 else throw e",
        "if (!(e is IOException)) throw e",
        "throw if (e is IOException) RuntimeException(e) else e",
        "val io = e is IOException; if (io) return 0; throw e",
    )

    fun `test the exception is ruled out by leaving early`() = ruledOut(
        "if (e is IOException) return 0; throw e",
        "if (e is IOException) { println(e); return 0 }; println(e); throw e",
        "if (e is IOException) continue; throw e",
        "if (e is IOException) break; throw e",
        "if (e is IOException) throw RuntimeException(e); throw e",
        "if (e is IOException) error(\"\"); throw e",
        "if (e is IOException) exitProcess(1); throw e",
        "if (e is IOException) { if (retry) return 0 else return 1 }; throw e",
        "if (e !is IOException) { println(e) } else { return 0 }; throw e",
        "if (retry) { if (e is IOException) return 0; throw e }",
    )

    fun `test conditions with and and or`() {
        ruledOut(
            "if (e is IOException || e is SQLException) return 0; throw e",
            "if (e is IOException || retry) return 0; throw e",
            "if (e !is IOException && retry) throw e",
            "if (!(e is IOException || retry)) throw e",
            "e is IOException || throw e",
            "e !is IOException && throw e",
        )
        mayBeRethrown(
            "if (e is IOException && retry) return 0; throw e",
            "if (e !is IOException || retry) throw e",
            "if (!(e is IOException && retry)) throw e",
            "e is IOException && throw e",
            "when (e) { is IOException if retry -> 0; else -> throw e }",
        )
    }

    fun `test casts`() = ruledOut(
        "val io = e as? IOException ?: throw e; println(io)",
        "e as? IOException ?: return 0; throw RuntimeException(e)",
    )

    fun `test the exception is still possible`() = mayBeRethrown(
        "throw e",
        "if (e is IOException) println(e); throw e",
        "if (e is SQLException) return 0; throw e",
        "if (retry) return 0; throw e",
        "if (e is IOException) throw e",
        "if (e is SQLException) println(e) else throw e",
        "when (e) { is SQLException -> 0; else -> throw e }",
        "when (e) { is IOException, is SQLException -> throw e; else -> 0 }",
        "if (e.cause is IOException) return 0; throw e",
        "when (e.cause) { is IOException -> 0; else -> throw e }",
        // A subclass is gone, but not the rest.
        "if (e is FileNotFoundException) return 0; throw e",
        "when (e) { is FileNotFoundException, is EOFException -> 0; else -> throw e }",
        "if (e is Retryable) return 0; throw e",
    )

    fun `test a check of another variable with the same name says nothing`() = mayBeRethrown(
        "listOf<Any>(1).forEach { e -> if (e is IOException) return 0 }; throw e",
        "val other: Any = 1; if (other is IOException) return 0; throw e",
        "var copy: Any = e; copy = 1; if (copy is IOException) return 0; throw e",
    )

    fun `test a check inside a lambda doesn't leave the catch block`() = mayBeRethrown(
        "listOf(1).forEach { if (e is IOException) return@forEach }; throw e",
        "val later = { if (e is IOException) error(\"\") }; later(); throw e",
    )

    fun `test each exception is judged on its own`() = check(
        """
        import java.io.*
        import java.sql.SQLException
        fun a() { try { io(); sql() } catch (e: Exception) { if (e is IOException) return; <w>throw e</w> } }
        @Throws(SQLException::class) fun b() { try { io(); sql() } catch (e: Exception) { if (e is IOException) return; throw e } }
        @Throws(IOException::class) fun c() { try { io(); sql() } catch (e: Exception) { if (e is IOException) return; <w>throw e</w> } }
        fun d() { try { io(); sql() } catch (e: Exception) { when (e) { is IOException -> {}; is SQLException -> {}; else -> throw e } } }
        fun e() { try { if (io() > 1) throw Exception() } catch (e: Exception) { if (e is RuntimeException) return; <w>throw e</w> } }
        """,
    )

    fun `test a helper that rethrows some exceptions`() {
        myFixture.addFileToProject(
            "helpers.kt",
            """
            import java.io.*
            import java.sql.SQLException
            fun byWhen(b: () -> Unit) { try { b() } catch (e: Exception) { when (e) { is IOException -> {}; else -> throw e } } }
            fun early(b: () -> Unit) { try { b() } catch (e: Exception) { if (e is IOException) return; throw e } }
            fun negated(b: () -> Unit) { try { b() } catch (e: Exception) { if (e !is IOException) throw e } }
            fun subclass(b: () -> Unit) { try { b() } catch (e: Exception) { if (e is FileNotFoundException) return; throw e } }
            fun firstClause(b: () -> Unit) { try { b() } catch (e: IOException) { throw e } catch (e: Exception) {} }
            fun shadowed(b: () -> Unit) { try { b() } catch (e: Exception) { try { println() } catch (e: Exception) { throw e } } }
            fun one(b: () -> Unit) { try { b() } catch (e: Exception) { throw if (e is SQLException) e else RuntimeException(e) } }
            """.trimIndent(),
        )
        check(
            """
            fun a() { byWhen { io(); <w>sql</w>() } }
            fun b() { early { io(); <w>sql</w>() } }
            fun c() { negated { io(); <w>sql</w>() } }
            fun d() { subclass { <w>io</w>(); <w>sql</w>() } }
            fun e() { firstClause { <w>io</w>(); sql() } }
            fun f() { shadowed { io(); sql() } }
            fun g() { one { io(); <w>sql</w>() } }
            """,
        )
    }

    fun `test a helper whose own exception type the caller's module can see`() = check(
        """
        import java.io.*
        class AppException : IOException()
        @Throws(AppException::class) fun app() {}
        inline fun safe(b: () -> Unit) { try { b() } catch (e: Exception) { if (e is AppException) return; throw e } }
        fun a() { safe { app() } }
        fun b() { safe { <w>io</w>() } }
        """,
    )
}
