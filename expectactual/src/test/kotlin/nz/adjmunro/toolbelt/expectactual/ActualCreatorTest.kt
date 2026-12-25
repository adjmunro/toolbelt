package nz.adjmunro.toolbelt.expectactual

import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.externalSystem.ExternalSystemModulePropertyManager
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.roots.ModifiableRootModel
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.ui.TestDialog
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.idea.codeInsight.inspections.KotlinNoActualForExpectInspection
import org.jetbrains.kotlin.psi.KtNamedDeclaration

/** Runs the quick fix from the editor and reads the files it leaves. */
class ActualCreatorTest : KmpTestCase() {
    fun `test one stub goes to the source set shared by all missing targets`() {
        val file = addFile("shared/commonMain/a/b/Platform.kt", "package a.b\n\nexpect fun name(): String\n")

        create(file, "name")

        assertText("shared/iosMain/a/b/Platform.ios.kt", "package a.b\n\nactual fun name(): String {\n    TODO(\"Not yet implemented\")\n}")
        assertText("shared/jvmMain/a/b/Platform.jvm.kt", "package a.b\n\nactual fun name(): String {\n    TODO(\"Not yet implemented\")\n}")
        assertText("shared/androidMain/a/b/Platform.android.kt", "package a.b\n\nactual fun name(): String {\n    TODO(\"Not yet implemented\")\n}")
        assertNull(findFile("shared/iosArm64Main/a/b/Platform.iosArm64.kt"))
        assertNoErrorsIn(file, "shared/androidMain/a/b/Platform.android.kt", "shared/jvmMain/a/b/Platform.jvm.kt")
    }

    fun `test a shared source set is not used when one of its targets has the actual`() {
        val file = addFile("shared/iosMain/a/A.kt", "package a\nexpect fun a()")
        addFile("shared/iosArm64Main/a/A.iosArm64.kt", "package a\nactual fun a() {}")

        create(file, "a()")

        assertNotNull(findFile("shared/iosSimulatorArm64Main/a/A.iosSimulatorArm64.kt"))
    }

    fun `test the source sets that already hold actuals win over a wider one`() {
        val file = addFile("core/commonMain/a/A.kt", "package a\nexpect fun a()\nexpect fun b()")
        for (target in listOf("android", "jvm", "js")) {
            addFile("core/${target}Main/a/A.$target.kt", "package a\nactual fun b() {}")
        }

        create(file, "a()")

        assertNull(findFile("core/jvmCommonMain/a/A.jvmCommon.kt"))
        assertText("core/jvmMain/a/A.jvm.kt", "package a\nactual fun b() {}\n\nactual fun a() {\n    TODO(\"Not yet implemented\")\n}")
    }

    fun `test the project's own file names are followed`() {
        addFile("shared/iosMain/a/Old.kt", "package a\nexpect fun old()")
        addFile("shared/iosArm64Main/a/IosArm64Old.kt", "package a\nactual fun old() {}")
        val file = addFile("shared/iosMain/a/New.kt", "package a\nexpect fun new()")

        create(file, "new")

        assertNotNull("its own convention", findFile("shared/iosArm64Main/a/IosArm64New.kt"))
        assertNotNull("its sibling's convention", findFile("shared/iosSimulatorArm64Main/a/IosSimulatorArm64New.kt"))
    }

    fun `test a file of the same name in another package is not touched`() {
        val file = addFile("shared/iosMain/a/A.kt", "package a\nexpect fun a()")
        addFile("shared/iosArm64Main/a/A.iosArm64.kt", "package other")
        addFile("shared/iosSimulatorArm64Main/a/A.iosSimulatorArm64.kt", "package a\nactual fun a() {}")

        create(file, "a()")

        assertText("shared/iosArm64Main/a/A.iosArm64.kt", "package other")
        assertTrue("actual fun a()" in textOf("shared/iosArm64Main/a/A.iosArm641.kt"))
    }

    fun `test functions keep modifiers and lose defaults, docs and the expect's own annotations`() {
        assertStub(
            """
            import kotlin.random.Random as Dice
            import kotlin.time.*
            import kotlin.math.PI

            /** Doc. */
            @Suppress("unused")
            @Deprecated("old")
            internal expect suspend inline fun <reified T : Any> Dice.roll(
                sides: Int = 6, // comment
                noinline block: (Duration) -> T? = { null },
                vararg names: String
            ): Map<String, T> where T : Comparable<T>
            """,
            """
            import kotlin.random.Random as Dice
            import kotlin.time.Duration

            @Deprecated("old")
            internal actual suspend inline fun <reified T : Any> Dice.roll(
                sides: Int,
                noinline block: (Duration) -> T?,
                vararg names: String
            ): Map<String, T> where T : Comparable<T> {
                TODO("Not yet implemented")
            }
            """,
        )
    }

    fun `test properties`() {
        assertStub(
            "expect var <T> List<T>.middle: T",
            """
            actual var <T> List<T>.middle: T
                get() = TODO("Not yet implemented")
                set(value) {
                    TODO("Not yet implemented")
                }
            """,
        )
    }

    fun `test a class with constructors, a superclass and members`() {
        assertStub(
            """
            abstract class Base
            interface Named

            expect abstract class Store<T : Any>(size: Int = 1) : Base, Named {
                constructor(name: String)
                val size: Int
                protected open fun load(key: String = ""): T?
                abstract fun save(value: T)
                companion object {
                    fun create(): Store<Any>
                }
            }
            """,
            """
            actual abstract class Store<T : Any> actual constructor(size: Int) : Base(), Named {
                actual constructor(name: String) : this(size = TODO("Not yet implemented")) {
                    TODO("Not yet implemented")
                }

                actual val size: Int
                    get() = TODO("Not yet implemented")

                protected actual open fun load(key: String): T? {
                    TODO("Not yet implemented")
                }

                actual abstract fun save(value: T)

                actual companion object {
                    actual fun create(): Store<Any> {
                        TODO("Not yet implemented")
                    }
                }
            }
            """,
        )
    }

    fun `test interfaces, enums and annotations`() {
        assertStub(
            "expect interface Shape {\n    val area: Double\n    fun draw()\n    open fun log()\n}",
            """
            actual interface Shape {
                actual val area: Double

                actual fun draw()

                actual open fun log() {
                    TODO("Not yet implemented")
                }
            }
            """,
        )
        assertStub("expect enum class Level { LOW, HIGH; fun next(): Level }", """
            actual enum class Level {
                LOW, HIGH;

                actual fun next(): Level {
                    TODO("Not yet implemented")
                }
            }
            """)
        assertStub("expect annotation class Mark(val name: String = \"\")", "actual annotation class Mark actual constructor(actual val name: String)")
    }

    fun `test a concrete class implements what it inherits, and only that`() {
        val supers = """
            interface Closer<T> {
                val name: String
                var last: T?
                fun close()
                suspend fun send(items: List<T>, at: kotlin.time.Duration, vararg flags: Int): Map<String, T>
                fun done() {}
                fun declared()
            }
        """.trimIndent()
        assertStub(
            "$supers\nexpect class Db : Closer<Int> {\n    override fun declared()\n}",
            """
            actual class Db : Closer<Int> {
                actual override fun declared() {
                    TODO("Not yet implemented")
                }

                override val name: String
                    get() = TODO("Not yet implemented")

                override var last: Int?
                    get() = TODO("Not yet implemented")
                    set(value) {
                        TODO("Not yet implemented")
                    }

                override fun close() {
                    TODO("Not yet implemented")
                }

                override suspend fun send(
                    items: List<Int>,
                    at: kotlin.time.Duration,
                    vararg flags: Int
                ): Map<String, Int> {
                    TODO("Not yet implemented")
                }
            }
            """,
        )
        assertStub("interface Closer { fun close() }\nexpect abstract class Db : Closer", "actual abstract class Db : Closer")
    }

    fun `test a value class is inlined on the JVM only`() {
        val file = addFile("shared/commonMain/a/A.kt", "package a\n\nexpect value class Id(val raw: String)\n")

        create(file, "value class")

        assertText("shared/jvmMain/a/A.jvm.kt", "package a\n\n@JvmInline\nactual value class Id actual constructor(actual val raw: String)")
        assertText("shared/iosMain/a/A.ios.kt", "package a\n\nactual value class Id actual constructor(actual val raw: String)")
    }

    fun `test imports join the ones a file already has`() {
        val file = addFile("core/jvmCommonMain/a/A.kt", "package a\n\nimport kotlin.random.Random\nimport kotlin.time.Duration\n\nexpect fun old(d: Duration)\nexpect fun new(d: Duration, r: Random)")
        addFile("core/jvmMain/a/A.jvm.kt", "package a\n\nimport kotlin.time.Duration\n\nactual fun old(d: Duration) {}\n")
        addFile("core/androidMain/a/A.android.kt", "package a\n\nactual fun old(d: kotlin.time.Duration) {}\n")

        create(file, "new")

        assertText(
            "core/jvmMain/a/A.jvm.kt",
            "package a\n\nimport kotlin.time.Duration\nimport kotlin.random.Random\n\nactual fun old(d: Duration) {}\n\nactual fun new(d: Duration, r: Random) {\n    TODO(\"Not yet implemented\")\n}",
        )
        assertNoErrorsIn(file, "core/jvmMain/a/A.jvm.kt", "core/androidMain/a/A.android.kt")
    }

    fun `test one undo removes every stub`() {
        val file = addFile("shared/commonMain/a/A.kt", "package a\nexpect fun a()")
        addFile("shared/jvmMain/a/A.jvm.kt", "package a\n")
        create(file, "a()")
        assertTrue("actual" in textOf("shared/jvmMain/a/A.jvm.kt"))

        TestDialogManager.setTestDialog(TestDialog.OK, testRootDisposable)
        runInEdtAndWait {
            UndoManager.getInstance(project).undo(null)
            PsiDocumentManager.getInstance(project).commitAllDocuments()
        }

        assertEquals("package a", textOf("shared/jvmMain/a/A.jvm.kt").trim())
        assertNull(findFile("shared/iosMain/a/A.ios.kt"))
        assertNull(findFile("shared/androidMain/a/A.android.kt"))
    }

    fun `test nothing is written when a file stays read-only, and everything when it is made writable`() {
        val file = addFile("core/jvmCommonMain/a/A.kt", "package a\nexpect fun a()\nexpect fun b()")
        val target = addFile("core/jvmMain/a/A.jvm.kt", "package a\nactual fun b() {}")
        setWritable(target, false)
        try {
            // Nobody answers the question here, which counts as no.
            val creator = ActualCreator(project)
            val plans = runReadActionBlocking { creator.plan(psi(file).declarations.filterIsInstance<KtNamedDeclaration>().take(1)) }
            assertEquals(2, plans.size)
            runInEdtAndWait { creator.create(plans) }
            assertText("core/jvmMain/a/A.jvm.kt", "package a\nactual fun b() {}")
            assertNull("the other target is left alone too", findFile("core/androidMain/a/A.android.kt"))

            // launchAction answers yes.
            create(file, "a()")
            assertTrue("actual fun a()" in textOf("core/jvmMain/a/A.jvm.kt"))
            assertTrue("actual fun a()" in textOf("core/androidMain/a/A.android.kt"))
        } finally {
            setWritable(target, true)
        }
    }

    fun `test a name that the file imports from elsewhere is written in full`() = assertDateStub("import java.sql.Date\n\nactual fun old() { Date(1) }")

    fun `test a name that the file gets from a star import is written in full`() = assertDateStub("import java.sql.*\n\nactual fun old() { Date(1) }")

    fun `test a name that the file uses from its own package is written in full`() {
        addFile("core/jvmMain/a/Date.kt", "package a\nclass Date")
        assertDateStub("actual fun old() { Date() }")
    }

    private fun assertDateStub(existing: String) {
        val file = addFile("core/jvmCommonMain/a/A.kt", "package a\n\nimport java.util.Date\n\nexpect fun old()\nexpect fun new(d: Date): List<Date>")
        addFile("core/jvmMain/a/A.jvm.kt", "package a\n\n$existing\n")
        addFile("core/androidMain/a/A.android.kt", "package a\n\nactual fun old() {}\n")

        create(file, "new")

        assertText("core/jvmMain/a/A.jvm.kt", "package a\n\n$existing\n\nactual fun new(d: java.util.Date): List<java.util.Date> {\n    TODO(\"Not yet implemented\")\n}")
        assertTrue("import java.util.Date" in textOf("core/androidMain/a/A.android.kt"))
        assertNoErrorsIn(file, "core/jvmMain/a/A.jvm.kt", "core/androidMain/a/A.android.kt")
    }

    fun `test a class of the shared package is written in full where an import hides it`() {
        val file = addFile("core/jvmCommonMain/a/A.kt", "package a\nclass Date\nexpect fun new(d: Date)")
        addFile("core/jvmMain/a/A.jvm.kt", "package a\n\nimport java.sql.Date\n")

        create(file, "new")

        assertTrue("fun new(d: a.Date)" in textOf("core/jvmMain/a/A.jvm.kt"))
        assertTrue("fun new(d: Date)" in textOf("core/androidMain/a/A.android.kt"))
        assertNoErrorsIn(file, "core/jvmMain/a/A.jvm.kt")
    }

    fun `test a class of the target's own package does not replace one of Kotlin's`() {
        addFile("core/jvmMain/a/Result.kt", "package a\nclass Result<T>")
        val file = addFile("core/jvmCommonMain/a/A.kt", "package a\nexpect fun ask(): Result<Int>")

        create(file, "ask")

        assertTrue("fun ask(): kotlin.Result<Int>" in textOf("core/jvmMain/a/A.jvm.kt"))
        assertTrue("fun ask(): Result<Int>" in textOf("core/androidMain/a/A.android.kt"))
        assertNoErrorsIn(file, "core/jvmMain/a/A.jvm.kt")
    }

    fun `test an opt-in for the whole file reaches the stub, together with the declaration's own`() {
        addFile("core/jvmCommonMain/x/Marks.kt", "package x\n@RequiresOptIn annotation class One\n@RequiresOptIn annotation class Two\n@One class A\n@Two class B")
        val file = addFile(
            "core/jvmCommonMain/a/A.kt",
            "@file:OptIn(One::class)\npackage a\n\nimport x.*\n\nexpect fun first(a: A)\n@OptIn(Two::class) expect fun second(a: A, b: B)",
        )
        addFile("core/androidMain/a/A.android.kt", "@file:OptIn(One::class)\npackage a\n\nimport x.One\n")

        create(file, "first")
        create(file, "second")

        val jvm = textOf("core/jvmMain/a/A.jvm.kt")
        assertTrue(jvm, "@OptIn(One::class)\nactual fun first" in jvm)
        assertTrue(jvm, "@OptIn(Two::class, One::class)\nactual fun second" in jvm)
        val android = textOf("core/androidMain/a/A.android.kt")
        assertTrue(android, "import x.A\n" in android && "\n\nactual fun first" in android)
        assertNoErrorsIn(file, "core/jvmMain/a/A.jvm.kt", "core/androidMain/a/A.android.kt")
    }

    fun `test a source set without a folder in the project model gets Kotlin's default one`() {
        val module = ModuleManager.getInstance(project).findModuleByName("app.shared.iosArm64Main")!!
        val url = ModuleRootManager.getInstance(module).contentEntries.single().url
        val properties = ExternalSystemModulePropertyManager.getInstance(module)
        fun change(path: String?, model: (ModifiableRootModel) -> Unit) = runInEdtAndWait {
            WriteAction.run<Throwable> { properties.setLinkedProjectPath(path) }
            ModuleRootModificationUtil.updateModel(module) { model(it) }
        }
        change("/shared") { model -> model.contentEntries.forEach(model::removeContentEntry) }
        try {
            val file = addFile("shared/iosMain/a/A.kt", "package a\nexpect fun a()")
            addFile("shared/iosSimulatorArm64Main/a/A.iosSimulatorArm64.kt", "package a\nactual fun a() {}")
            create(file, "a()")
            assertTrue("actual fun a()" in textOf("shared/iosArm64Main/a/A.iosArm64.kt"))
        } finally {
            change(null) { it.addContentEntry(url).addSourceFolder("$url/kotlin", false) }
        }
    }

    private fun setWritable(file: VirtualFile, writable: Boolean) = runInEdtAndWait { WriteAction.run<Throwable> { file.isWritable = writable } }

    /** [body] goes in jvmCommonMain, so there is one stub for android and one for jvm. Checks one, and that it compiles. */
    private fun assertStub(body: String, expected: String) {
        val file = addFile("core/jvmCommonMain/a/Stub.kt", "package a\n\n${body.trimIndent()}\n")
        create(file, "expect")
        assertText("core/jvmMain/a/Stub.jvm.kt", "package a\n\n${expected.trimIndent()}")
        assertNoErrorsIn(file, "core/jvmMain/a/Stub.jvm.kt")
        runInEdtAndWait {
            WriteAction.run<Throwable> {
                listOf("core/jvmMain/a/Stub.jvm.kt", "core/androidMain/a/Stub.android.kt")
                    .forEach { findFile(it)!!.delete(this) }
            }
        }
    }

    private fun create(file: VirtualFile, at: String) {
        myFixture.enableInspections(MissingActualInspection(), KotlinNoActualForExpectInspection())
        myFixture.configureFromExistingVirtualFile(file)
        val text = myFixture.editor.document.text
        runInEdtAndWait { myFixture.editor.caretModel.moveToOffset(text.lastIndexOf("expect", text.indexOf(at))) }
        val fix = myFixture.filterAvailableIntentions("Create all missing actuals in").single()
        myFixture.launchAction(fix)
        runInEdtAndWait { PlatformTestUtil.dispatchAllEventsInIdeEventQueue() }
    }

    private fun assertText(path: String, expected: String) = assertEquals(expected, textOf(path).trimEnd())

    private fun assertNoErrorsIn(expect: VirtualFile, vararg paths: String) {
        for (file in listOf(expect) + paths.map { findFile(it)!! }) {
            myFixture.configureFromExistingVirtualFile(file)
            val errors = myFixture.doHighlighting(HighlightSeverity.ERROR).map { "${it.text}: ${it.description}" }
            assertEquals(file.name, emptyList<String>(), errors)
        }
    }
}
