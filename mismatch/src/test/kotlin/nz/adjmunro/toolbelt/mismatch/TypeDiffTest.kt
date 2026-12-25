package nz.adjmunro.toolbelt.mismatch

import junit.framework.TestCase

/** The diff and its wording on their own, for the cases that real code rarely gives or that depend on length. */
class TypeDiffTest : TestCase() {
    private val any = type("kotlin.Any")
    private val int = type("kotlin.Int")
    private val long = type("kotlin.Long")
    private val string = type("kotlin.String")

    fun `test matching types have no difference`() {
        assertNull(diffTypes(int, int))
        assertNull(diffTypes(nullable(int), int))
        assertNull(diffTypes(list(any), list(int)))
        assertNull(diffTypes(any, function(int, returns = int)))
        assertNull(diffTypes(int, type("kotlin.Nothing")))
        assertNull(diffTypes(function(int, returns = any), function(any, returns = int)))
        assertNull(diffTypes(mutableList(Star), mutableList(Projection(int))))
        assertNull(diffTypes(mutableList(Projection(any, Variance.OUT)), mutableList(Projection(int))))
    }

    fun `test an exact position accepts no subtype`() {
        assertEquals("MutableList<needs Any got Int>", text(mutableList(Projection(any)), mutableList(Projection(int))))
        assertEquals("needs nullable Int", text(nullable(int), int, position = Position.EXACT))
    }

    fun `test a consumed type is compared the other way round`() {
        assertNull(diffTypes(int, any, Position.CONSUMES))
        assertEquals("needs Any, got Int", text(any, int, position = Position.CONSUMES))
        assertEquals("needs nullable Int", text(nullable(int), int, position = Position.CONSUMES))
    }

    fun `test two inversions cancel out`() {
        val expected = function(function(any, returns = int), returns = int)
        assertNull(diffTypes(expected, function(function(int, returns = int), returns = int)))
        val swapped = function(function(int, returns = int), returns = int)
        assertEquals("((needs Int got Any) -> …) -> …", text(swapped, expected))
    }

    fun `test a type from Java matches with and without null`() {
        val platform = FlexibleNode(string, nullable(string))
        assertNull(diffTypes(string, platform))
        assertNull(diffTypes(mutableList(Projection(string)), mutableList(Projection(platform))))
        assertNull(diffTypes(mutableList(Projection(nullable(string))), mutableList(Projection(platform))))
        assertEquals("needs Int, got String", text(int, platform))
        assertEquals("needs String, got Int", text(platform, int))
    }

    fun `test nested types from Java stay cheap to compare`() {
        fun nested(depth: Int, inner: TypeNode): TypeNode {
            val type = if (depth == 0) inner else list(nested(depth - 1, inner))
            return FlexibleNode(type, nullable(type))
        }
        val comparisons = (1..6).map { depth ->
            val differ = TypeDiffer()
            val diff = differ.diffTypes(nested(depth, int), nested(depth, string), Position.PRODUCES)
            assertEquals("List<".repeat(depth) + "needs Int got String" + ">".repeat(depth), HintText(80, true).write(diff!!).plainText)
            differ.comparisons
        }
        val perLevel = comparisons.zipWithNext { a, b -> b - a }
        assertEquals("$comparisons: each level should add the same few comparisons", 1, perLevel.toSet().size)
        assertTrue("$comparisons", perLevel.first() <= 16)
    }

    fun `test an unresolved part is not blamed`() {
        assertNull(diffTypes(int, UnknownNode))
        assertNull(diffTypes(list(int), list(UnknownNode)))
        assertNull(diffTypes(int, list(UnknownNode)))
        assertEquals("Map<needs Int got String, …>", text(map(int, int), map(string, UnknownNode)))
    }

    fun `test Composable functions`() {
        val plain = function(returns = int)
        val composable = plain.copy(modifiers = setOf(COMPOSABLE))
        assertEquals("needs @Composable function", text(composable, plain))
        assertEquals("needs non-@Composable function", text(plain, composable))
        assertEquals(
            "needs suspend () -> …, got @Composable () -> …",
            text(plain.copy(modifiers = setOf(SUSPEND)), composable, position = Position.EXACT),
        )
    }

    fun `test captured types`() {
        val captured = CapturedNode(Projection(any, Variance.OUT))
        assertEquals("needs Int, got Any", text(int, captured))
        assertEquals("needs out Any, got Int", text(captured, int))
    }

    fun `test an intersection fits if one part does`() {
        val both = IntersectionNode(listOf(int, string))
        assertNull(diffTypes(string, both))
        assertEquals("needs Long, got Int & String", text(long, both))
        assertEquals("needs String, got Int", text(both, int))
        assertEquals("List<needs Long got Int>", text(list(long), IntersectionNode(listOf(string, list(int)))))
    }

    fun `test two classes with one full name`() {
        assertEquals("needs Foo, got another Foo", HintText(80, true).write(Different(Projection(type("a.Foo")), Projection(type("a.Foo")))).plainText)
    }

    fun `test a long hint loses its outer types first, then arguments, then letters`() {
        val expected = map(string, list(pair(type("app.CustomerResponse"), list(int))))
        val actual = map(string, list(pair(type("app.SupplierResponse"), list(int))))
        fun hint(length: Int) = text(expected, actual, length = length).also { assertTrue("$it at $length", it.length <= length) }

        assertEquals("Map<…, List<Pair<A: needs CustomerResponse got SupplierResponse, …>>>", hint(80))
        assertEquals("…List<Pair<A: needs CustomerResponse got SupplierResponse, …>>", hint(65))
        assertEquals("…Pair<A: needs CustomerResponse got SupplierResponse, …>", hint(58))
        assertEquals("needs CustomerResponse, got SupplierResponse", hint(50))
        assertEquals("needs Customer…, got Supplier…", hint(30))
    }

    fun `test long arguments are left out before names are cut`() {
        val expected = type("app.Repository", map(string, list(int)))
        val actual = type("app.Service", map(string, list(int)))
        assertEquals("needs Repository<Map<String, List<Int>>>, got Service<Map<String, List<Int>>>", text(expected, actual))
        assertEquals("needs Repository<Map<…>>, got Service<Map<…>>", text(expected, actual, length = 70))
        assertEquals("needs Repository<…>, got Service<…>", text(expected, actual, length = 40))
    }

    fun `test names that differ only at the end keep their ends`() {
        assertEquals(
            "needs …ResponseDto, got …sponseEntity",
            text(type("a.UserProfileResponseDto"), type("a.UserProfileResponseEntity"), length = 37),
        )
    }

    fun `test the first of several differences when both sides don't fit`() {
        val expected = map(string, list(int))
        val actual = map(int, list(string))
        assertEquals("needs Map<String, List<Int>>, got Map<Int, List<String>>", text(expected, actual))
        assertEquals("Map<needs String got Int, …> +1 more", text(expected, actual, length = 40))
    }

    fun `test a long name in a nullability hint`() {
        val name = type("a.AbstractSingletonProxyFactoryBean")
        assertEquals("needs non-null AbstractSingle…", text(name, nullable(name), length = 30))
    }

    fun `test names can be switched off`() {
        assertEquals("Pair<…, B: needs Int got String>", text(pair(int, int), pair(int, string)))
        assertEquals("Pair<…, needs Int got String>", text(pair(int, int), pair(int, string), nameParameters = false))
        val named = function(int, returns = int).copy(parameters = listOf(FunctionParameter("id", int)))
        assertEquals("(needs Int got String) -> …", text(named, function(string, returns = int), nameParameters = false))
    }

    fun `test each side has its own colour`() {
        val segments = HintText(80, true).write(diffTypes(list(int), list(string))!!)
        assertEquals(
            listOf(
                Segment("List<needs ", Segment.Role.CONTEXT),
                Segment("Int", Segment.Role.EXPECTED),
                Segment(" got ", Segment.Role.CONTEXT),
                Segment("String", Segment.Role.ACTUAL),
                Segment(">", Segment.Role.CONTEXT),
            ),
            segments,
        )
    }

    private fun text(
        expected: TypeNode,
        actual: TypeNode,
        length: Int = 80,
        position: Position = Position.PRODUCES,
        nameParameters: Boolean = true,
    ): String = HintText(length, nameParameters).write(checkNotNull(diffTypes(expected, actual, position)) { "no difference" }).plainText

    private fun type(name: String, vararg arguments: TypeNode) =
        ClassNode(ClassName(name.substringBeforeLast('.'), name.substringAfterLast('.')), arguments.map { Projection(it) })

    private fun nullable(type: TypeNode) = type.withNullable(true)

    private fun list(type: TypeNode) =
        type("kotlin.collections.List", type).copy(parameters = listOf(Parameter("E", Variance.OUT)))

    private fun mutableList(argument: Argument) =
        ClassNode(ClassName("kotlin.collections", "MutableList"), listOf(argument), listOf(Parameter("E")))

    private fun map(key: TypeNode, value: TypeNode) =
        type("kotlin.collections.Map", key, value).copy(parameters = listOf(Parameter("K"), Parameter("V", Variance.OUT)))

    private fun pair(a: TypeNode, b: TypeNode) =
        type("kotlin.Pair", a, b).copy(parameters = listOf(Parameter("A", Variance.OUT), Parameter("B", Variance.OUT)))

    private fun function(vararg parameters: TypeNode, returns: TypeNode) = FunctionNode(
        name = ClassName("kotlin", "Function${parameters.size}"),
        parameters = parameters.map { FunctionParameter(null, it) },
        returnType = returns,
    )
}
