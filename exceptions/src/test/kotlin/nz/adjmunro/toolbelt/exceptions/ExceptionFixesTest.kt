package nz.adjmunro.toolbelt.exceptions

import com.intellij.codeInsight.intention.impl.preview.IntentionPreviewPopupUpdateProcessor
import com.intellij.codeInsight.intention.preview.IntentionPreviewInfo
import com.intellij.codeInspection.actions.CleanupInspectionUtil
import com.intellij.psi.PsiDocumentManager

class ExceptionFixesTest : CheckedExceptionsTestCase() {
    private val surround = "Surround with try/catch"

    fun `test surround keeps the receiver, shortens the name and selects the body`() {
        applyFix(
            surround,
            """
            import java.nio.file.*
            fun f(p: Path) {
                Files.createDirectories(p)
            }
            """,
            """
            import java.io.IOException
            import java.nio.file.*
            fun f(p: Path) {
                try {
                    Files.createDirectories(p)
                } catch (e: IOException) {
                    <selection>TODO("Handle IOException")</selection>
                }
            }
            """,
        )
        assertEmpty(warnings())
    }

    fun `test surround keeps a variable in scope`() = applyFix(
        surround,
        """
        import java.io.IOException
        fun f() {
            val x = io()
            println(x)
        }
        """,
        """
        import java.io.IOException
        fun f() {
            val x = try {
                io()
            } catch (e: IOException) {
                TODO("Handle IOException")
            }
            println(x)
        }
        """,
    )

    fun `test surround an expression body`() = applyFix(
        surround,
        """
        import java.io.IOException
        fun f() = 1 + io()
        """,
        """
        import java.io.IOException
        fun f() = try {
            1 + io()
        } catch (e: IOException) {
            TODO("Handle IOException")
        }
        """,
    )

    fun `test surround an if branch without braces`() = applyFix(
        surround,
        """
        import java.io.IOException
        fun f(b: Boolean) {
            if (b) io() else println()
        }
        """,
        """
        import java.io.IOException
        fun f(b: Boolean) {
            if (b) try {
                io()
            } catch (e: IOException) {
                TODO("Handle IOException")
            } else println()
        }
        """,
    )

    fun `test surround goes inside the lambda`() = applyFix(
        surround,
        """
        import java.io.IOException
        fun f(e: java.util.concurrent.Executor) {
            e.execute {
                io()
            }
        }
        """,
        """
        import java.io.IOException
        fun f(e: java.util.concurrent.Executor) {
            e.execute {
                try {
                    io()
                } catch (e: IOException) {
                    TODO("Handle IOException")
                }
            }
        }
        """,
    )

    fun `test surround writes one catch per unrelated exception`() = applyFix(
        surround,
        """
        import java.io.*
        import java.sql.SQLException
        @Throws(FileNotFoundException::class, IOException::class, SQLException::class) fun many() {}
        fun f() {
            many()
        }
        """,
        """
        import java.io.*
        import java.sql.SQLException
        @Throws(FileNotFoundException::class, IOException::class, SQLException::class) fun many() {}
        fun f() {
            try {
                many()
            } catch (e: IOException) {
                TODO("Handle IOException")
            } catch (e: SQLException) {
                TODO("Handle SQLException")
            }
        }
        """,
    )

    fun `test surround is not offered where a try cannot help`() {
        val broken = "class A { @Throws(java.io.IOException::class) operator fun component1() = 1 }\n"
        assertDoesntContain(fixNames("${broken}fun f(a: A) { val (x) = a }"), surround)
        // In a file of its own. The Kotlin plugin would go on taking it for the class before it, and the IDE checks at random
        // for caches like that and fails the test.
        assertDoesntContain(fixNames("class B : java.io.FileInputStream(\"x\")", "B.kt"), surround)
    }

    fun `test add catch goes after the last catch and before finally`() = applyFix(
        "Add catch for IOException",
        """
        import java.io.*
        fun f() {
            try {
                io()
            } catch (e: FileNotFoundException) {
                println()
            } finally {
                println()
            }
        }
        """,
        """
        import java.io.*
        fun f() {
            try {
                io()
            } catch (e: FileNotFoundException) {
                println()
            } catch (e: IOException) {
                <selection>TODO("Handle IOException")</selection>
            } finally {
                println()
            }
        }
        """,
    )

    fun `test add catch to a try with only finally`() = applyFix(
        "Add catch for IOException",
        """
        import java.io.IOException
        fun f() {
            try {
                io()
            } finally {
            }
        }
        """,
        """
        import java.io.IOException
        fun f() {
            try {
                io()
            } catch (e: IOException) {
                TODO("Handle IOException")
            } finally {
            }
        }
        """,
    )

    fun `test add catch is only offered for a try that would catch it`() {
        val inside = "import java.sql.*\nimport java.util.concurrent.*\nfun f(e: Executor) {\n    try {\n        CALL\n    } catch (e: SQLException) {}\n}"
        assertContainsElements(fixNames(inside.replace("CALL", "listOf(1).map { io() }")), "Add catch for IOException")
        assertDoesntContain(fixNames(inside.replace("CALL", "e.execute { io() }")), "Add catch for IOException")
    }

    fun `test add catch is not offered for a try around a lambda that may run later`() {
        val later = "var saved: () -> Unit = {}\nfun later(b: () -> Unit) { saved = b }\n"
        val names = fixNames("${later}fun a() { try { later { io() } } catch (e: IllegalStateException) {} }")
        assertContainsElements(names, "Surround with try/catch")
        assertEmpty(names.filter { it.startsWith("Add catch") })
    }

    fun `test add Throws below the KDoc`() = applyFix(
        "Add @Throws(IOException::class) to 'f'",
        """
        import java.io.IOException

        /** Reads. */
        fun f() {
            io()
        }
        """,
        """
        import java.io.IOException

        /** Reads. */
        @Throws(IOException::class)
        fun f() {
            io()
        }
        """,
    )

    fun `test add Throws imports the exception`() {
        applyFix(
            "Add @Throws(IOException::class) to 'f'",
            "fun f() = io()",
            """
            import java.io.IOException

            @Throws(IOException::class)
            fun f() = io()
            """,
        )
        assertEmpty(warnings())
    }

    fun `test add Throws appends to every form of the annotation`() {
        val name = "Add @Throws(IOException::class) to 'f'"
        fun appended(before: String, after: String) =
            applyFix(name, "import java.io.*\nimport java.sql.*\n@Throws($before)\nfun f() = io()", "import java.io.*\nimport java.sql.*\n@Throws($after)\nfun f() = io()")
        appended("SQLException::class", "SQLException::class, IOException::class")
        appended("exceptionClasses = [SQLException::class]", "exceptionClasses = [SQLException::class, IOException::class]")
        appended("exceptionClasses = arrayOf(SQLException::class)", "exceptionClasses = arrayOf(SQLException::class, IOException::class)")
        appended("", "IOException::class")
    }

    fun `test add Throws keeps the comments in the annotation`() {
        val head = "import java.io.*\nimport java.sql.*\n"
        for ((before, after) in listOf(
            "(\n    // from the driver\n    SQLException::class, // rare\n)" to "(\n    // from the driver\n    SQLException::class, IOException::class, // rare\n)",
            "(exceptionClasses = [\n    // rare\n    SQLException::class\n])" to "(exceptionClasses = [\n    // rare\n    SQLException::class, IOException::class\n])",
        )) {
            applyFix("Add @Throws(IOException::class) to 'f'", "$head@Throws$before\nfun f() = io()", "$head@Throws$after\nfun f() = io()")
        }
    }

    fun `test add Throws finds the annotation under any name`() {
        fun appended(label: String, before: String, after: String) {
            applyFix("Add @Throws(IOException::class) to $label", before, after)
            assertEmpty(warnings())
        }
        val getter = "import java.io.*\nimport java.sql.*\n@get:Throws(CLASSES)\nval x: Int get() = io()"
        appended("the getter of 'x'", getter.replace("CLASSES", "SQLException::class"), getter.replace("CLASSES", "SQLException::class, IOException::class"))
        val setter = "import java.io.*\nimport java.sql.*\n@set:Throws(CLASSES)\nvar x: Int\n    get() = 1\n    set(value) { io() }"
        appended("the setter of 'x'", setter.replace("CLASSES", "SQLException::class"), setter.replace("CLASSES", "SQLException::class, IOException::class"))
        val alias = "import java.io.*\nimport java.sql.*\nimport kotlin.Throws as Raises\n@Raises(CLASSES)\nfun f() = io()"
        appended("'f'", alias.replace("CLASSES", "SQLException::class"), alias.replace("CLASSES", "SQLException::class, IOException::class"))
    }

    fun `test add Throws leaves another annotation called Throws alone`() {
        myFixture.addFileToProject("other.kt", "package other\nannotation class Throws(val why: String)")
        applyFix(
            "Add @Throws(IOException::class) to the getter of 'x'",
            "import java.io.IOException\n@set:Throws(IOException::class)\nvar x: Int\n    get() = io()\n    set(value) {}",
            "import java.io.IOException\n@set:Throws(IOException::class)\nvar x: Int\n    @Throws(IOException::class)\n    get() = io()\n    set(value) {}",
        )
        applyFix(
            "Add @Throws(IOException::class) to 'f'",
            "import java.io.IOException\nimport other.Throws\n@Throws(\"x\")\nfun f() = io()",
            "import java.io.IOException\nimport other.Throws\n@kotlin.Throws(IOException::class)\n@Throws(\"x\")\nfun f() = io()",
        )
    }

    /** Applies the fix at every problem the way Inspect Code and "Fix all" do. */
    private fun assertBatch(fix: String, code: String, expected: String) {
        open(code)
        val problems = runInspection()
        val type = problems.first().fixes!!.single { it.name.startsWith(fix) }.javaClass
        CleanupInspectionUtil.getInstance().applyFixes(project, fix, problems, type, false)
        PsiDocumentManager.getInstance(project).commitAllDocuments()
        assertEquals(expected.trimIndent(), myFixture.editor.document.text)
        assertEmpty(warnings())
    }

    fun `test add Throws to everything at once`() = assertBatch(
        "Add @Throws",
        """
        import java.io.*
        import java.sql.*
        fun f(p: File) {
            io()
            FileInputStream(p)
            sql()
            io()
        }
        fun g(p: File) {
            FileInputStream(p)
            io()
        }
        """,
        """
        import java.io.*
        import java.sql.*
        @Throws(IOException::class, SQLException::class)
        fun f(p: File) {
            io()
            FileInputStream(p)
            sql()
            io()
        }
        @Throws(IOException::class)
        fun g(p: File) {
            FileInputStream(p)
            io()
        }
        """,
    )

    fun `test add catch to everything at once`() = assertBatch(
        "Add catch",
        """
        import java.io.*
        import java.sql.*
        fun f(p: File) {
            try {
                io()
                FileInputStream(p)
                sql()
                io()
            } finally {
            }
        }
        """,
        """
        import java.io.*
        import java.sql.*
        fun f(p: File) {
            try {
                io()
                FileInputStream(p)
                sql()
                io()
            } catch (e: IOException) {
                TODO("Handle IOException")
            } catch (e: SQLException) {
                TODO("Handle SQLException")
            } finally {
            }
        }
        """,
    )

    fun `test surround everything at once`() = assertBatch(
        "Surround",
        """
        import java.io.*
        fun f() {
            println(io() + io())
            io()
        }
        """,
        """
        import java.io.*
        fun f() {
            try {
                println(io() + io())
            } catch (e: IOException) {
                TODO("Handle IOException")
            }
            try {
                io()
            } catch (e: IOException) {
                TODO("Handle IOException")
            }
        }
        """,
    )

    fun `test add Throws to a getter`() {
        applyFix(
            "Add @Throws(IOException::class) to the getter of 'x'",
            """
            import java.io.IOException
            val x: Int
                get() = io()
            """,
            """
            import java.io.IOException
            val x: Int
                @Throws(IOException::class)
                get() = io()
            """,
        )
        assertEmpty(warnings())
    }

    fun `test add Throws to a constructor`() {
        val name = "Add @Throws(IOException::class) to the constructor of 'A'"
        applyFix(
            name,
            "import java.io.IOException\nclass A(val y: Int) {\n    val x = io()\n}",
            "import java.io.IOException\nclass A @Throws(IOException::class) constructor(val y: Int) {\n    val x = io()\n}",
        )
        assertEmpty(warnings())
        applyFix(
            name,
            "import java.io.IOException\nclass A {\n    val x = io()\n}",
            "import java.io.IOException\nclass A @Throws(IOException::class) constructor() {\n    val x = io()\n}",
        )
        applyFix(
            name,
            "import java.io.IOException\nclass A {\n    val x = io()\n    constructor(y: Int)\n    constructor() : this(1)\n}",
            "import java.io.IOException\nclass A {\n    val x = io()\n    @Throws(IOException::class)\n    constructor(y: Int)\n    constructor() : this(1)\n}",
        )
    }

    fun `test add Throws is not offered where callers would never see it`() {
        fun offered(code: String) = fixNames(code).any { it.startsWith("Add @Throws") }
        assertFalse("an override", offered("class A : Runnable { override fun run() { io() } }"))
        assertFalse("another thread", offered("fun f() { kotlin.concurrent.thread { io() } }"))
        assertFalse("a lambda kept for later", offered("fun f() { val g = { io() } }"))
        assertFalse("a top-level property", offered("val x = io()"))
    }

    fun `test the JVM needs no CancellationException on a suspend function`() = applyFix(
        "Add @Throws(IOException::class) to 'f'",
        "import java.io.IOException\nsuspend fun f() = io()",
        "import java.io.IOException\n@Throws(IOException::class)\nsuspend fun f() = io()",
    )

    fun `test the fixes have previews`() {
        open("fun f() {\n    val x = lazy { io() }\n}")
        myFixture.editor.caretModel.moveToOffset(warnings().single().startOffset)
        fun preview(name: String) = myFixture.getIntentionPreviewText(myFixture.findSingleIntention(name))
        val wrapped = "import java.io.IOException\n\nfun f() {\n    val x = lazy {\n        try {\n            io()\n        } catch (e: IOException) {\n" +
            "            TODO(\"Handle IOException\")\n        }\n    }\n}"
        assertEquals(wrapped, preview(surround))
        fun html(name: String) = (IntentionPreviewPopupUpdateProcessor.getPreviewInfo(
            project, myFixture.findSingleIntention(name), myFixture.file, myFixture.editor,
        ) as IntentionPreviewInfo.Html).content().toString()
        assertEquals(
            "Adds this to the ignored exceptions in Settings, Tools, Toolbelt, Checked Exceptions:<br/><code>java.io.IOException</code>",
            html("Ignore IOException in this project"),
        )
        assertEquals("Adds this line to .callthough.throws in the project root:<br/><code>kotlin.lazy initializer</code>", html("Lambda of 'lazy' runs in place"))
        assertEquals("Adds this line to .ignore.throws in the project root:<br/><code>kotlin.lazy initializer</code>", html("Lambda of 'lazy' handles exceptions"))
        assertEquals("a preview changes nothing", listOf("java.lang.InterruptedException"), IgnoredExceptions.getInstance(project).patterns)
        for (note in LambdaNote.entries) assertNull("a preview writes nothing", myFixture.findFileInTempDir(note.fileName))
    }
}
