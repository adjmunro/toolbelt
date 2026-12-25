package nz.adjmunro.toolbelt.mismatch

import com.intellij.openapi.application.runReadActionBlocking
import org.jetbrains.kotlin.psi.KtFile
import kotlin.time.Duration
import kotlin.time.measureTimedValue

/** The hints must not make the IDE analyse a file twice. */
class CostTest : MismatchTestCase() {
    fun `test hints cost little once the Kotlin highlighter has run`() {
        for (warmUp in 1..3) measure(warmUp)
        val runs = (4..8).map { measure(it) }
        val cold = runs.map { it.first }.sorted()[2]
        val warm = runs.map { it.second }.sorted()[2]
        println("Reading the errors of a ${code(0).lines().size}-line file took $cold on its own and $warm after the highlighter")
        // About 1 in 100 in practice. The margin is for a busy machine.
        assertTrue("$warm after highlighting, $cold without", warm < cold / 4)
    }

    /** The time for the hints when nothing else has analysed the file, and when the highlighter just has. */
    private fun measure(run: Int): Pair<Duration, Duration> {
        myFixture.configureByText("cold.kt", code(run))
        val cold = find()
        open(code(run + 100), "warm.kt")
        val warm = find()
        assertEquals(CLASSES, hints().size)
        return cold to warm
    }

    private fun find(): Duration {
        val (found, time) = measureTimedValue { runReadActionBlocking { MismatchFinder.find(myFixture.file as KtFile) } }
        assertEquals(CLASSES, found.size)
        return time
    }

    private fun code(run: Int) = "package run$run\n" + (1..CLASSES).joinToString("\n") {
        """
        class Repository$it<T : Any>(private val cache: MutableMap<String, List<T>>) {
            private val names = cache.keys.map { key -> key.trim().uppercase() }.filter { name -> name.isNotEmpty() }

            fun load(key: String, fallback: () -> List<T>): List<T> {
                val rows = cache[key] ?: run {
                    val fresh = fallback().filter { row -> row.toString().isNotEmpty() }
                    cache.put(key, fresh)
                    fresh.also { println("loaded " + it.map { row -> row.hashCode() } + key) }
                }
                return rows.sortedWith(compareBy({ row -> row.hashCode() }, { row -> row.toString() }))
            }

            fun group(limit: Int): Map<Char, List<String>> =
                names.take(limit).groupBy { name -> name.first() }.mapValues { (_, group) -> group.sorted().distinct() }

            fun wrong(): Map<String, List<Int>> = names.associateWith { name -> listOf(name) }

            fun count(): Int = cache.values.sumOf { rows -> rows.count { row -> row.hashCode() > names.size } }
        }
        """.trimIndent()
    }

    private companion object {
        const val CLASSES = 50
    }
}
