package nz.adjmunro.toolbelt.bongocat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The rhythm, against the timings in docs/bongo-cat-vetting.md. */
class DrummingTest {
    private val drumming = Drumming()
    private var bam = true

    private fun key(at: Long): Frame? {
        drumming.advance(at, bam)
        drumming.keyTyped(at)
        return drumming.frame
    }

    private fun frameAt(time: Long): Frame? {
        drumming.advance(time, bam)
        return drumming.frame
    }

    /** Keys 100 ms apart. Returns the time of the last one. */
    private fun run(keys: Int, from: Long = 0): Long {
        repeat(keys) { key(from + it * 100L) }
        return from + (keys - 1) * 100L
    }

    @Test
    fun `quick keys swap hands, starting on the right`() {
        assertEquals(listOf(Frame.RIGHT, Frame.LEFT, Frame.RIGHT, Frame.LEFT), listOf(0L, 100L, 200L, 699L).map(::key))
    }

    @Test
    fun `a pause starts again on the right`() {
        key(0)
        key(100)
        key(200)

        assertEquals(Frame.RIGHT, key(700))
        assertEquals(Frame.LEFT, key(800))
    }

    @Test
    fun `both paws go up after half a second and the cat leaves after one`() {
        key(0)

        assertEquals(Frame.RIGHT, frameAt(499))
        assertEquals(Frame.MIDDLE, frameAt(500))
        assertEquals(Frame.MIDDLE, frameAt(999))
        assertNull(frameAt(1000))
    }

    @Test
    fun `nineteen keys are not enough for BAM and twenty are`() {
        val nineteenth = run(19)
        assertEquals(Frame.MIDDLE, frameAt(nineteenth + 500))

        val twentieth = run(20, from = 10_000)
        assertEquals(Frame.BAM, frameAt(twentieth + 500))
    }

    @Test
    fun `BAM shakes, then grows and fades, then the cat leaves`() {
        val start = run(20) + 500
        frameAt(start)

        assertEquals(true, drumming.isShaking(start + 299))
        assertEquals(0f, drumming.bamProgress(start + 299), 0f)
        assertEquals(false, drumming.isShaking(start + 300))
        assertEquals(0.5f, drumming.bamProgress(start + 900), 0.001f)
        assertEquals(Frame.BAM, frameAt(start + 1499))
        assertNull(frameAt(start + 1500))
    }

    @Test
    fun `keys during BAM wait for its end and count as one`() {
        val start = run(20) + 500
        frameAt(start)
        repeat(30) { assertEquals(Frame.BAM, key(start + 10 + it * 40L)) }

        assertEquals(Frame.RIGHT, frameAt(start + 1500))
        assertEquals("no second BAM from the waiting keys", Frame.MIDDLE, frameAt(start + 2000))
    }

    @Test
    fun `with BAM off a long run ends like a short one`() {
        bam = false
        val last = run(40)

        assertEquals(Frame.MIDDLE, frameAt(last + 500))
        assertNull(frameAt(last + 1000))
    }

    @Test
    fun `it asks to be woken at each change and never when it is gone`() {
        assertNull(drumming.untilNextChange(0))
        key(0)
        assertEquals(500L, drumming.untilNextChange(0))
        frameAt(500)
        assertEquals(500L, drumming.untilNextChange(500))
        frameAt(1000)
        assertNull(drumming.untilNextChange(1000))
    }
}
