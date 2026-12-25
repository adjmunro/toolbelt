package nz.adjmunro.toolbelt.bongocat

/** The pictures. [file] sits next to this class in the jar. */
internal enum class Frame(val file: String) {
    LEFT("bongo_left.png"),
    RIGHT("bongo_right.png"),
    MIDDLE("bongo_middle.png"),
    BAM("bongo_bam.png"),
}

/**
 * Which picture to show when. Knows only the times of key events. All times are in milliseconds, from any
 * clock that never goes backwards. The numbers are the original plugin's, see docs/bongo-cat-vetting.md.
 */
internal class Drumming {
    /** Null when the cat is gone. */
    var frame: Frame? = null
        private set

    private var lastKey = 0L
    private var keysInRun = 0
    private var bamStart = 0L
    private var keyDuringBam = false

    val isBam: Boolean get() = frame == Frame.BAM

    fun keyTyped(now: Long) {
        when {
            isBam -> keyDuringBam = true
            keysInRun > 0 && now - lastKey < PAUSE -> {
                keysInRun++
                lastKey = now
                frame = if (frame == Frame.RIGHT) Frame.LEFT else Frame.RIGHT
            }
            else -> {
                keysInRun = 1
                lastKey = now
                frame = Frame.RIGHT
            }
        }
    }

    /** Catches up with the time. Call it before [keyTyped], and whenever [untilNextChange] has passed. */
    fun advance(now: Long, bamEnabled: Boolean) {
        if (isBam) {
            if (now - bamStart < BAM_SHAKE + BAM_GROW) return
            frame = null
            // However many keys came during the effect, they start one new run. Otherwise it would set itself off again.
            if (keyDuringBam) keyTyped(now)
            keyDuringBam = false
            return
        }
        if (keysInRun > 0 && now - lastKey >= PAUSE) {
            if (bamEnabled && keysInRun >= BAM_KEYS) {
                frame = Frame.BAM
                bamStart = now
            } else {
                frame = Frame.MIDDLE
            }
            keysInRun = 0
        }
        if (frame == Frame.MIDDLE && now - lastKey >= HIDE) frame = null
    }

    /** Null when nothing will change without a key, so no timer has to run. */
    fun untilNextChange(now: Long): Long? = when (frame) {
        null -> null
        Frame.BAM -> BAM_TICK
        Frame.MIDDLE -> lastKey + HIDE - now
        else -> lastKey + PAUSE - now
    }?.coerceAtLeast(1)

    fun isShaking(now: Long): Boolean = isBam && now - bamStart < BAM_SHAKE

    /** From 0 to 1 while the BAM picture grows and fades. */
    fun bamProgress(now: Long): Float =
        if (isBam) ((now - bamStart - BAM_SHAKE).toFloat() / BAM_GROW).coerceIn(0f, 1f) else 0f

    companion object {
        const val PAUSE = 500L
        const val HIDE = 1000L
        const val BAM_KEYS = 20
        const val BAM_SHAKE = 300L
        const val BAM_GROW = 1200L
        private const val BAM_TICK = 25L
    }
}
