package nz.adjmunro.toolbelt.blame

import com.intellij.util.text.DateFormatUtil
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** Turns a blame result into the text shown in the editor and the status bar. */
object BlameText {
    /** Null when there is nothing to show, for instance because every field is switched off. */
    fun format(
        blame: LineBlame,
        settings: BlameSettings.Data,
        relativeDates: Boolean = settings.relativeDates,
        now: Instant = Instant.now(),
    ): String? = when (blame) {
        LineBlame.Uncommitted -> "Uncommitted"
        is LineBlame.Committed -> {
            val who = blame.author.oneLine().takeIf { settings.showAuthor }
            val date = blame.date.takeIf { settings.showDate }?.let { if (relativeDates) relative(it, now) else absolute(it) }
            val message = blame.subject.oneLine().takeIf { settings.showMessage }?.shorten(settings.maxMessageLength)
            val whoAndWhen = listOfNotNull(who, date).filter { it.isNotEmpty() }.joinToString(", ")
            listOfNotNull(whoAndWhen, message).filter { it.isNotEmpty() }.joinToString(" · ").ifEmpty { null }
        }
        LineBlame.Nothing, LineBlame.NotLoaded, LineBlame.NotReady -> null
    }

    /** Follows Settings, System Settings, Date Formats, and the system time zone. */
    fun absolute(date: Instant): String = DateFormatUtil.formatDateTime(date.toEpochMilli())

    /**
     * The platform's formatPrettyDateTime falls back to a plain date after yesterday, and
     * formatBetweenDates never says "yesterday", so this is our own.
     */
    fun relative(date: Instant, now: Instant, zone: ZoneId = ZoneId.systemDefault()): String {
        val minutes = ChronoUnit.MINUTES.between(date, now)
        // A commit can come from a machine whose clock runs a little fast. Further ahead than that, show the date.
        if (minutes < -5) return absolute(date)
        if (minutes < 1) return "just now"
        if (minutes < 60) return ago(minutes, "minute")
        val hours = minutes / 60
        if (hours < 24) return ago(hours, "hour")

        val from = date.atZone(zone).toLocalDate()
        val to = now.atZone(zone).toLocalDate()
        val days = ChronoUnit.DAYS.between(from, to)
        val months = ChronoUnit.MONTHS.between(from, to)
        return when {
            days <= 1 -> "yesterday"
            days < 7 -> ago(days, "day")
            months < 1 -> ago(days / 7, "week")
            months < 12 -> ago(months, "month")
            else -> ago(months / 12, "year")
        }
    }

    private fun ago(count: Long, unit: String) = if (count == 1L) "1 $unit ago" else "$count ${unit}s ago"

    /** A tab or a stray control character would paint as a box. */
    private fun String.oneLine() = replace(Regex("[\\p{Cc}\\s]+"), " ").trim()

    /** Counts code points, so an emoji is never cut in half. */
    private fun String.shorten(max: Int): String =
        if (codePointCount(0, length) <= max) this
        else substring(0, offsetByCodePoints(0, (max - 1).coerceAtLeast(0))).trimEnd() + "…"
}
