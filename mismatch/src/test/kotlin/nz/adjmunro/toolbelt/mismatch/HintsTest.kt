package nz.adjmunro.toolbelt.mismatch

import kotlinx.coroutines.runBlocking
import org.jetbrains.kotlin.idea.core.script.k2.configurations.KotlinScriptService

/** Code samples and the exact hints they get. */
class HintsTest : MismatchTestCase() {
    fun `test where a mismatch can be`() = check(
        """
        fun take(x: Int) {}
        fun argument() = take("a") ⟹ needs Int, got String
        fun named() = take(x = 1.5) ⟹ needs Int, got Double
        fun returned(): Int { return "a" } ⟹ needs Int, got String
        fun body(): Int = "a" ⟹ needs Int, got String
        fun default(x: Int = "a") {} ⟹ needs Int, got String
        val initialiser: Int = "a" ⟹ needs Int, got String
        val getter: Int get() = "a" ⟹ needs Int, got String
        val getterType: Int get(): String = "" ⟹ needs Int, got String
        val delegate: Int by lazy { "a" } ⟹ needs Int, got String
        var variable: Int = 1
        fun assignment() { variable = "a" } ⟹ needs Int, got String
        fun condition(x: Int) { if (x) {} } ⟹ needs Boolean, got Int
        fun loop(x: Int) { while (x) {} } ⟹ needs Boolean, got Int
        fun branch(x: Int) = when { x -> 1; else -> 2 } ⟹ needs Boolean, got Int
        fun thrown() { throw "a" } ⟹ needs Throwable, got String
        class Setter { var a: Int = 1; set(value: String) {} } ⟹ needs Int, got String
        enum class Entry(val x: Int) { A("a") } ⟹ needs Int, got String
        open class Parent(x: Int); class Child : Parent("a") ⟹ needs Int, got String
        class Delegating : Runnable by "" ⟹ needs Runnable, got String
        annotation class Note(val x: Int); @Note("a") fun annotated() {} ⟹ needs Int, got String
        fun loopVariable() { for (i: String in listOf(1)) {} } ⟹ needs String, got Int
        fun index(list: List<Int>) = list["a"] ⟹ needs Int, got String
        fun store(map: MutableMap<String, Int>) { map["a"] = 1L } ⟹ needs Int, got Long
        """,
    )

    fun `test operators`() = check(
        """
        class C {
            operator fun compareTo(other: C): String = ""
            operator fun inc(): String = ""
            operator fun plus(other: Int): C = this
        }
        fun t() {
            var c = C()
            c++ ⟹ needs C, got String
            C() < C() ⟹ needs Int, got String
            C() + "a" ⟹ needs Int, got String
            val (a: String, b: String) = "a" to 1 ⟹ needs String, got Int
        }
        """,
    )

    fun `test destructuring names the variable`() = check(
        """
        class C { operator fun component1() = 1; operator fun component2() = "" }
        fun value(c: C) { val (a: String, b: Int) = c } ⟹ a: needs String, got Int · b: needs Int, got String
        fun loop(l: List<C>) { for ((a: String, b: Int) in l) {} } ⟹ a: needs String, got Int · b: needs Int, got String
        fun lambda(l: List<C>) { l.forEach { (a, b: Int) -> } } ⟹ needs Int, got String
        fun nested(l: List<C>) {
            val (outer) = run {
                for ((
                    a: String, ⟹ needs String, got Int
                    b: String,
                ) in l) {}
                C()
            }
        }
        """,
    )

    fun `test overrides`() = check(
        """
        open class Base<T> {
            open fun load(): T = TODO()
            open val all: List<T> = TODO()
            open var count: Int = 1
        }
        class Derived : Base<Int>() {
            override fun load(): String = "" ⟹ needs Int, got String
            override val all: List<String> = listOf() ⟹ List<needs Int got String>
            override var count: String = "" ⟹ needs Int, got String
        }
        class Untyped : Base<Int>() {
            /** A comment. */
            @Suppress("unused")
            override fun load() = "" ⟹ needs Int, got String
        }
        """,
    )

    fun `test bounds of type parameters`() = check(
        """
        class Numbers<T : Number>
        val a: Numbers<String>? = null ⟹ needs Number, got String
        fun <T : Number> sum(x: T) {}
        fun t() { sum("a") } ⟹ needs Number, got String
        """,
    )

    fun `test nullability alone names the type once`() = check(
        """
        fun take(x: String) {}
        fun argument(s: String?) = take(s) ⟹ needs non-null String
        fun literal() = take(null) ⟹ needs non-null String
        val initialiser: String = null ⟹ needs non-null String
        fun condition(x: Boolean?) { if (x) {} } ⟹ needs non-null Boolean
        fun nested(x: List<String?>) { val y: List<String> = x } ⟹ List<needs non-null String>
        fun deep(x: Map<Int, List<String?>>) { val y: Map<Int, List<String>> = x } ⟹ Map<…, List<needs non-null String>>
        fun outer(x: Map<Int, List<String>?>) { val y: Map<Int, List<String>> = x } ⟹ Map<…, needs non-null List>
        fun invariant(x: MutableList<String>) { val y: MutableList<String?> = x } ⟹ MutableList<needs nullable String>
        fun function(x: (() -> Unit)?) { val y: () -> Unit = x } ⟹ needs non-null function
        fun superclass(x: ArrayList<Int>?) { val y: Collection<Int> = x } ⟹ needs non-null Collection
        """,
    )

    fun `test only the part of a generic type that differs`() = check(
        """
        fun a(x: Map<String, List<Int>>) { val y: Map<String, List<Long>> = x } ⟹ Map<…, List<needs Long got Int>>
        fun b(x: Map<Int, String>) { val y: Map<String, String> = x } ⟹ Map<needs String got Int, …>
        fun c(x: List<List<Set<Int>>>) { val y: List<List<Set<Char>>> = x } ⟹ List<List<Set<needs Char got Int>>>
        fun d(x: List<Set<Int>>) { val y: List<List<Int>> = x } ⟹ List<needs List<Int> got Set<Int>>
        fun e(x: Array<Int>) { val y: IntArray = x } ⟹ needs IntArray, got Array<Int>
        """,
    )

    fun `test several differences show both sides`() = check(
        """
        fun a(x: Pair<String, Int>) { val y: Pair<Int, String> = x } ⟹ needs Pair<Int, String>, got Pair<String, Int>
        fun b(x: Triple<Int, Int, Int>) { val y: Triple<Long, Int, Char> = x } ⟹ needs Triple<Long, …, Char>, got Triple<Int, …, Int>
        fun c(x: List<Int>?) { val y: List<Long> = x } ⟹ needs List<Long>, got List<Int>?
        fun d(x: Map<Int?, Int>) { val y: Map<Int, Long> = x } ⟹ needs Map<Int, Long>, got Map<Int?, Int>
        """,
    )

    fun `test naming the type parameter`() = check(
        """
        class User; class UserDto
        class Screen<State, Event, Effect>
        fun a(x: Result<UserDto>) { val y: Result<User> = x } ⟹ Result<T: needs User got UserDto>
        fun b(x: Screen<Int, Int, Int>) { val y: Screen<Int, Int, Long> = x } ⟹ Screen<…, Effect: needs Long got Int>
        fun c(x: Screen<Int, Int, Int>) { val y: Screen<Int, Long, Int> = x } ⟹ Screen<…, Event: needs Long got Int, …>
        fun d(x: Result<User?>) { val y: Result<User> = x } ⟹ Result<T: needs non-null User>
        """,
    )

    fun `test a subclass is compared as the class that is needed`() = check(
        """
        class Names : ArrayList<String>()
        fun a(x: ArrayList<String>) { val y: List<Int> = x } ⟹ List<needs Int got String>
        fun b(x: Names) { val y: Collection<Int> = x } ⟹ Collection<needs Int got String>
        fun c(x: List<Names>) { val y: List<List<Int>> = x } ⟹ List<List<needs Int got String>>
        fun d(x: List<String>) { val y: ArrayList<String> = x } ⟹ needs ArrayList<String>, got List<String>
        fun e(x: Names) { val y: Int = x } ⟹ needs Int, got Names
        """,
    )

    fun `test function types`() = check(
        """
        fun a(x: (Int) -> Unit) { val y: (String) -> Unit = x } ⟹ (needs String got Int) -> …
        fun b(x: (Int, Int) -> Unit) { val y: (Int, Long) -> Unit = x } ⟹ (…, needs Long got Int) -> …
        fun c(x: (Int) -> Int) { val y: (Int) -> String = x } ⟹ (…) -> needs String got Int
        fun d(x: () -> Int) { val y: () -> String = x } ⟹ () -> needs String got Int
        fun e(x: Int.() -> Unit) { val y: String.() -> Unit = x } ⟹ (needs String got Int).() -> …
        fun f(x: Int.(Int) -> Unit) { val y: Int.(Long) -> Unit = x } ⟹ ….(needs Long got Int) -> …
        fun g(x: (id: Int) -> Unit) { val y: (id: String) -> Unit = x } ⟹ (id: needs String got Int) -> …
        fun h(x: (Int, Int) -> Unit) { val y: (Int) -> Unit = x } ⟹ needs (Int) -> Unit, got (Int, Int) -> Unit
        fun i(x: (Int) -> Int) { val y: (String) -> String = x } ⟹ needs (String) -> String, got (Int) -> Int
        fun j(x: (String) -> Unit) { val y: (String?) -> Unit = x } ⟹ (needs nullable String) -> …
        fun k(x: (Any) -> Unit) { val y: (List<Int>) -> Int = x } ⟹ (…) -> needs Int got Unit
        fun l(x: (List<Int>) -> Unit) { val y: (List<Any>) -> Unit = x } ⟹ (List<needs Any got Int>) -> …
        fun m(x: List<(Int) -> Unit>) { val y: List<(Long) -> Unit> = x } ⟹ List<(needs Long got Int) -> …>
        fun n(x: (Int) -> Unit) { val y: Int = x } ⟹ needs Int, got (Int) -> Unit
        """,
    )

    fun `test suspend functions`() = check(
        """
        fun a(x: suspend () -> Unit) { val y: () -> Unit = x } ⟹ needs non-suspend function
        fun b(x: List<() -> Unit>) { val y: List<suspend () -> Unit> = x } ⟹ List<needs suspend function>
        fun c(x: (Int) -> Unit) { val y: suspend (String) -> Unit = x } ⟹ (needs String got Int) -> …
        fun d(x: suspend (Int) -> Unit) { val y: (String) -> Unit = x } ⟹ needs (String) -> …, got suspend (Int) -> …
        """,
    )

    fun `test lambdas`() = check(
        """
        fun run(f: (String) -> Int) {}
        fun <T> compute(f: () -> T): T = f()
        fun t() {
            run { "x" } ⟹ needs Int, got String
            run { text ->
                println(text)
                text ⟹ needs Int, got String
            }
            run { a: Int -> 1 } ⟹ needs String, got Int
            run(fun(s: String): String = s) ⟹ (…) -> needs Int got String
            val x: Int = compute { "x" } ⟹ needs Int, got String
        }
        """,
    )

    fun `test expressions over several lines`() = check(
        """
        val chain: Int = listOf(1) 
            .map { it + 1 }
            .filter { ⟹ needs Int, got List<Int>
                it > 1
            }
        val builder: List<Int> = buildList<String> { ⟹ List<needs Int got String>
            add("a")
        }
        val sum: Int = 1.0 +
            2.0
        fun t(flag: Boolean) {
            val x: Int = if (flag) {
                println()
                1
            } else {
                "a" ⟹ needs Int, got String
            }
        }
        """.replace("listOf(1) \n", "listOf(1)\n").replace("1.0 +\n", "1.0 + ⟹ needs Int, got Double\n"),
    )

    fun `test the branch at fault is blamed`() = check(
        """
        fun a(x: Int): Int = when (x) {
            1 -> 1
            2 -> "two" ⟹ needs Int, got String
            3 -> null ⟹ needs non-null Int
            4 -> TODO()
            else -> try {
                x
            } catch (e: Exception) {
                1.5 ⟹ needs Int, got Double
            }
        }
        fun b(flag: Boolean): Long = if (flag) 1 else "a" ⟹ needs Long, got String
        fun c(flag: Boolean): Int = if (flag) "a" else "b" ⟹ needs Int, got String
        fun take(x: Long) {}
        fun literal(flag: Boolean) = take(if (flag) 1 else "a") ⟹ needs Long, got String
        fun negative(flag: Boolean) = take(if (flag) -1 else "a") ⟹ needs Long, got String
        fun d(x: Int?): String = x ?: "a" ⟹ needs String, got Int
        fun e(x: String?): String = x ?: 1 ⟹ needs String, got Int
        """,
    )

    fun `test several mismatches on one line`() = check(
        """
        fun two(a: Int, b: String) {}
        fun t(longVariableName: Double) {
            two("a", 1) ⟹ "a": needs Int, got String · 1: needs String, got Int
            two(longVariableName, listOf("abcdefghijkl")) ⟹ longVariableN…: needs Int, got Double · listOf(…): needs String, got List<…>
        }
        """,
    )

    fun `test the longest hint is for the whole line`() {
        val code = """
            class Customer; class Supplier
            fun f(a: Int, b: Customer, c: Int, d: Int) {}
            fun t(s: Supplier) { f("a", s, "c", "d") }
        """.trimIndent()
        fun hint(length: Int): String {
            settings { copy(maxLength = length) }
            open(code)
            return hints().single().also { assertTrue("${it.length} of $length: $it", it.length <= length) }
        }
        assertEquals(
            "\"a\": needs Int, got String · s: needs Customer, got Supplier · \"c\": needs Int, got String · \"d\": needs Int, got String",
            hint(200),
        )
        assertEquals("\"a\": needs Int, got String · s: needs Customer, got Supplier and 2 more", hint(80))
        assertEquals("\"a\": needs Int, got String and 3 more", hint(50))
        assertEquals("needs Int, got Str… and 3 more", hint(30))
        assertEquals("the tooltip has them all", 4, "Needs".toRegex().findAll(tooltip()).count())
    }

    fun `test a short hint leaves its room to a longer one`() = check(
        """
        class Customer; class Supplier
        fun f(a: Map<String, Map<String, Customer>>, b: Int) {}
        fun t(x: Map<String, Map<String, Supplier>>) = f(x, null) ⟹ x: Map<…, Map<…, needs Customer got Supplier>> · null: needs non-null Int
        """,
    )

    fun `test type aliases`() = check(
        """
        typealias UserId = String
        typealias Names = List<String>
        typealias Handler = (String) -> Unit
        fun a(x: UserId) { val y: Int = x } ⟹ needs Int, got UserId (= String)
        fun b(x: Names) { val y: List<Int> = x } ⟹ List<needs Int got String>
        fun c(x: Handler) { val y: Int = x } ⟹ needs Int, got Handler (= (String) -> Unit)
        fun d(x: UserId?) { val y: UserId = x } ⟹ needs non-null UserId
        fun e(x: ArrayList<Int>) { val y: Int = x } ⟹ needs Int, got ArrayList<Int>
        fun f(x: Handler?) { val y: Handler = x } ⟹ needs non-null Handler
        """,
    )

    fun `test type parameters`() = check(
        """
        fun <T> a(x: T) { val y: Any = x } ⟹ needs non-null T
        fun <T> b(x: T) { val y: T & Any = x } ⟹ needs non-null T
        fun <T> c(x: T?) { val y: T = x } ⟹ needs non-null T
        fun <T> d(x: T) { val y: Int = x } ⟹ needs Int, got T
        fun <T> e() { val y: T = "a" } ⟹ needs T, got String
        fun <T : List<String>> f(x: T) { val y: List<Int> = x } ⟹ List<needs Int got String>
        class Box<T> {
            fun <T> other(): Box<T> = this ⟹ Box<T: needs T of other got T of Box>
        }
        fun <String> shadow(x: String) { val y: kotlin.String = x } ⟹ needs String, got String of shadow
        """,
    )

    fun `test variance and projections`() = check(
        """
        fun a(x: Array<out Number>) { val y: Array<Number> = x } ⟹ Array<needs Number got out Number>
        fun b(x: MutableList<*>) { val y: MutableList<Any> = x } ⟹ MutableList<needs Any got *>
        fun c(x: List<*>) { val y: List<Int> = x } ⟹ List<needs Int got *>
        fun d(x: Array<in Int>) { val y: Array<out Int> = x } ⟹ Array<needs out Int got in Int>
        fun e(x: Comparable<Int>) { val y: Comparable<String> = x } ⟹ Comparable<T: needs String got Int>
        fun f(x: MutableList<Int>) { val y: MutableList<Number> = x } ⟹ MutableList<needs Number got Int>
        fun g(x: MutableList<out Number>) { val y: Int = x.first() } ⟹ needs Int, got Number
        """,
    )

    fun `test declared variance decides which way round to compare`() = check(
        """
        interface Sink<in T>; class Inv<T>; class Two<in A, out B>
        fun a(x: Sink<String>) { val y: Sink<Any> = x } ⟹ Sink<T: needs Any got String>
        fun b(x: Sink<Any>) { val y: Sink<String> = x }
        fun c(x: Sink<Sink<Any>>) { val y: Sink<Sink<String>> = x } ⟹ Sink<T: Sink<T: needs String got Any>>
        fun d(x: Two<String, Int>) { val y: Two<Any, Long> = x } ⟹ needs Two<Any, Long>, got Two<String, Int>
        fun e(x: Inv<in Int>) { val y: Inv<in Number> = x } ⟹ Inv<T: needs Number got Int>
        fun f(x: Inv<Number>) { val y: Inv<out Int> = x } ⟹ Inv<T: needs Int got Number>
        fun g(x: Sink<Inv<Int>>) { val y: Sink<Inv<Any>> = x } ⟹ Sink<T: Inv<T: needs Any got Int>>
        fun h(x: (Sink<Any>) -> Unit) { val y: (Sink<String>) -> Unit = x } ⟹ (Sink<T: needs String got Any>) -> …
        fun i(x: Sink<String>) { val y: Sink<String?> = x } ⟹ Sink<T: needs nullable String>
        fun j(x: Sink<Inv<String?>>) { val y: Sink<Inv<String>> = x } ⟹ Sink<T: Inv<T: needs non-null String>>
        fun k(x: Inv<in String>) { val y: Inv<in String?> = x } ⟹ Inv<T: needs nullable String>
        fun l(x: (String) -> String?) { val y: (String?) -> String = x } ⟹ needs (String?) -> String, got (String) -> String?
        """,
    )

    fun `test references and classes used as functions`() = check(
        """
        fun named(i: Int): String = ""
        val a: (Int) -> Int = ::named ⟹ (…) -> needs Int got String
        val b: (String) -> String = ::named ⟹ (i: needs String got Int) -> …
        val c: () -> String = ::named ⟹ needs () -> String, got (Int) -> String
        class Call : (Int) -> String { override fun invoke(p: Int) = "" }
        val d: (String) -> String = Call() ⟹ (needs String got Int) -> …
        fun e(x: String.(Int) -> Unit) { val y: (String, String) -> Unit = x } ⟹ (…, needs String got Int) -> …
        fun f(x: () -> Unit) { val y: Runnable = x } ⟹ needs Runnable, got () -> Unit
        """,
    )

    fun `test inner classes and aliases that move arguments`() = check(
        """
        class Outer<T> { inner class Inner<U>; inner class Plain }
        typealias Swap<A, B> = Map<B, A>
        fun a(x: Outer<Int>.Inner<String>) { val y: Outer<String>.Inner<String> = x } ⟹ Outer.Inner<T: needs String got Int, …>
        fun b(x: Outer<Int>.Plain) { val y: Outer<String>.Plain = x } ⟹ Outer.Plain<T: needs String got Int>
        fun c(x: Swap<Int, String>) { val y: Swap<String, String> = x } ⟹ Map<…, needs String got Int>
        """,
    )

    fun `test a value behind a star is called what it can be used as`() = check(
        """
        class Shelf<T : List<String>> { fun top(): T = TODO() }
        abstract class Node<T : Node<T>> { abstract fun next(): T }
        fun a(x: Array<*>) { val y: Int = x[0] } ⟹ needs Int, got Any?
        fun b(x: Array<*>) { val y: Any = x[0] } ⟹ needs non-null Any
        fun c(x: Array<*>) { val y: Int = x[0] ?: 1 } ⟹ needs Int, got Any
        fun d(x: MutableList<in Int>) { val y: Int = x.first() } ⟹ needs Int, got Any?
        fun e(x: Shelf<*>) { val y: List<Int> = x.top() } ⟹ List<needs Int got String>
        fun f(x: Node<*>) { val y: Int = x.next().next() } ⟹ needs Int, got Node<*>
        """,
    )

    fun `test intersections and anonymous objects`() = check(
        """
        interface A; interface B
        fun a(x: Any) { if (x is A && x is B) { val y: Int = x } } ⟹ needs Int, got A & B
        val b: Int = object : Runnable { override fun run() {} } ⟹ needs Int, got object : Runnable
        val c: Int = object {} ⟹ needs Int, got object
        """,
    )

    fun `test types from Java`() {
        myFixture.addFileToProject(
            "p/J.java",
            """
            package p;
            import java.util.*;
            public class J {
                public static String text() { return null; }
                public static List<String> list() { return null; }
                public static List<List<Map<String, String>>> nested() { return null; }
                @org.jetbrains.annotations.Nullable public static String maybe() { return null; }
                @io.reactivex.rxjava3.annotations.Nullable public static String onlyWarns() { return null; }
                public static void take(List<Integer> x) {}
            }
            """.trimIndent(),
        )
        check(
            """
            import p.J
            val a: Int = J.text() ⟹ needs Int, got String
            val b: List<Int> = J.list() ⟹ List<needs Int got String>
            val n: List<List<Map<String, Int>>> = J.nested() ⟹ List<List<Map<…, needs Int got String>>>
            val c: String = J.maybe() ⟹ needs non-null String
            val w: String = J.onlyWarns() ⟹ needs non-null String
            fun d() = J.take(listOf("a")) ⟹ List<needs Int got String>
            fun e() = J.take(1) ⟹ needs List<Int>, got Int
            """,
        )
    }

    fun `test classes that share a name`() {
        myFixture.addFileToProject("one/A.kt", "package app.one\nclass Same\nclass Outer { class Item }")
        myFixture.addFileToProject("two/A.kt", "package app.two\nclass Same\nclass Outer { class Item }\nclass Other { class Item }")
        check(
            """
            val a: app.one.Same = app.two.Same() ⟹ needs one.Same, got two.Same
            val b: app.one.Outer.Item = app.two.Outer.Item() ⟹ needs one.Outer.Item, got two.Outer.Item
            val c: app.one.Outer.Item = app.two.Other.Item() ⟹ needs Outer.Item, got Other.Item
            val d: java.util.Date = java.sql.Date(1)
            val e: java.sql.Date = java.util.Date() ⟹ needs sql.Date, got util.Date
            val f: List<app.one.Same> = listOf(app.two.Same()) ⟹ List<needs one.Same got two.Same>
            fun g() { class Same; val x: Same = app.one.Same() } ⟹ needs Same, got one.Same
            """,
        )
    }

    fun `test unresolved types stay quiet`() = check(
        """
        fun a(x: Undefined) { val y: Int = x }
        fun b(x: List<Undefined>) { val y: List<Int> = x }
        fun c() { val y: Int = undefined() }
        fun d(x: Map<String, Undefined>) { val y: Map<Int, Undefined> = x } ⟹ Map<needs Int got String, …>
        fun e(x: List<Undefined>) { val y: Int = x }
        """,
    )

    fun `test errors that are not a type mismatch stay quiet`() = check(
        """
        fun a(s: String?) = s.length
        fun b(s: String?) = s + 1
        fun c() = println(1, 2)
        fun d(x: MutableList<out Number>) { x.add(1) }
        fun e(x: Int) = x == "a"
        fun f(): Int {}
        val g = missing
        """,
    )

    fun `test Kotlin scripts`() {
        myFixture.configureByText("a.kts", "")
        // The IDE highlights no script until this has run. It does so by itself when a script is opened.
        runBlocking { KotlinScriptService.getInstance(project).load(myFixture.file.virtualFile) }
        check(
            """
            val x: Int = "a" ⟹ needs Int, got String
            listOf(1).forEach { y: String -> } ⟹ needs Int, got String
            """,
            "a.kts",
        )
    }
}
