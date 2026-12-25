package nz.adjmunro.toolbelt.blame

import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.util.text.DateFormatUtil
import com.intellij.util.text.DateTimeFormatManager
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

class BlameTextTest : BasePlatformTestCase() {
    private val now = LocalDateTime.of(2026, 3, 15, 10, 0)

    fun `test relative dates`() {
        assertRelative("just now", now)
        assertRelative("just now", now.minusSeconds(59))
        assertRelative("1 minute ago", now.minusMinutes(1))
        assertRelative("5 minutes ago", now.minusMinutes(5))
        assertRelative("59 minutes ago", now.minusMinutes(59))
        assertRelative("1 hour ago", now.minusMinutes(60))
        assertRelative("23 hours ago", now.minusHours(23))
        assertRelative("yesterday", now.minusHours(24))
        assertRelative("yesterday", now.minusHours(33))
        assertRelative("2 days ago", now.minusHours(35))
        assertRelative("6 days ago", now.minusDays(6))
        assertRelative("1 week ago", now.minusDays(7))
        assertRelative("1 week ago", now.minusDays(13))
        assertRelative("3 weeks ago", now.minusDays(21))
        assertRelative("1 month ago", now.minusMonths(1))
        assertRelative("11 months ago", now.minusMonths(12).plusDays(1))
        assertRelative("1 year ago", now.minusYears(1))
        assertRelative("20 years ago", now.minusYears(20))
    }

    fun `test a clock that runs fast is forgiven, a date in the future is shown as it is`() {
        assertRelative("just now", now.plusMinutes(4))
        val future = now.plusDays(3).atZone(ZoneId.systemDefault()).toInstant()
        assertEquals(BlameText.absolute(future), BlameText.relative(future, now.atZone(ZoneId.systemDefault()).toInstant()))
    }

    fun `test days are counted on the reader's calendar`() {
        val commit = Instant.parse("2026-03-14T01:00:00Z")
        val later = Instant.parse("2026-03-15T23:00:00Z")

        assertEquals("yesterday", BlameText.relative(commit, later, ZoneId.of("UTC")))
        // In Auckland it is already the 16th.
        assertEquals("2 days ago", BlameText.relative(commit, later, ZoneId.of("Pacific/Auckland")))
    }

    fun `test absolute dates follow the IDE's date format settings`() {
        val formats = DateTimeFormatManager.getInstance()
        val date = LocalDateTime.of(2026, 3, 14, 15, 9).atZone(ZoneId.systemDefault()).toInstant()
        val override = formats.isOverrideSystemDateFormat
        val pattern = formats.dateFormatPattern
        val use24 = formats.isUse24HourTime
        try {
            formats.isOverrideSystemDateFormat = true
            formats.setDateFormatPattern("yyyy/MM/dd")
            formats.isUse24HourTime = true
            formats.resetFormats()
            assertEquals("2026/03/14 15:09", BlameText.absolute(date).replace(",", ""))
            assertEquals(DateFormatUtil.formatDateTime(date.toEpochMilli()), BlameText.absolute(date))
        } finally {
            formats.isOverrideSystemDateFormat = override
            formats.setDateFormatPattern(pattern)
            formats.isUse24HourTime = use24
            formats.resetFormats()
        }
    }

    fun `test fields can be left out one by one`() {
        val all = BlameSettings.Data()
        assertEquals("Ada, just now · Fix it", text(all))
        assertEquals("just now · Fix it", text(all.copy(showAuthor = false)))
        assertEquals("Ada · Fix it", text(all.copy(showDate = false)))
        assertEquals("Ada, just now", text(all.copy(showMessage = false)))
        assertEquals("Fix it", text(all.copy(showAuthor = false, showDate = false)))
        assertNull(text(all.copy(showAuthor = false, showDate = false, showMessage = false)))
        assertEquals("Ada, just now", text(all, message = ""))
        assertEquals("just now · Fix it", text(all, author = ""))
    }

    fun `test long messages are cut to the chosen length`() {
        val ten = BlameSettings.Data(showAuthor = false, showDate = false, maxMessageLength = 10)
        assertEquals("1234567890", text(ten, message = "1234567890"))
        assertEquals("123456789…", text(ten, message = "12345678901"))
        assertEquals("no space before the ellipsis", "12345678…", text(ten, message = "12345678 90123"))
        assertEquals("an emoji is one character", "🎉".repeat(9) + "…", text(ten, message = "🎉".repeat(11)))
        assertEquals("tab", "a b", text(ten, message = "a\tb\u0007"))
    }

    private fun text(settings: BlameSettings.Data, author: String = "Ada", message: String = "Fix it"): String? {
        val now = Instant.now()
        return BlameText.format(LineBlame.Committed("f00", author, now, message, LightVirtualFile("root")), settings, now = now)
    }

    private fun assertRelative(expected: String, date: LocalDateTime) {
        val zone = ZoneId.of("UTC")
        assertEquals(expected, BlameText.relative(date.atZone(zone).toInstant(), now.atZone(zone).toInstant(), zone))
    }
}
