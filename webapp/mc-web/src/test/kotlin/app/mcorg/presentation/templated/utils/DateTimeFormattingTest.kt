package app.mcorg.presentation.templated.utils

import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.ZoneOffset
import java.time.ZonedDateTime
import kotlin.test.assertEquals

class DateTimeFormattingTest {
    private val now = ZonedDateTime.of(2026, 4, 9, 12, 0, 0, 0, ZoneOffset.UTC)

    @Test
    fun `a date is day, short month and year`() {
        assertEquals("9 Apr 2026", now.formatAsDate())
        assertEquals("1 Dec 2025", ZonedDateTime.of(2025, 12, 1, 23, 0, 0, 0, ZoneOffset.UTC).formatAsDate())
        assertEquals("9 Apr 2026", now.toInstant().formatAsDate())
    }

    @Test
    fun `recency is relative for a week, then the date`() {
        assertEquals("just now", now.minusSeconds(30).formatAsRelative(now))
        assertEquals("5m ago", now.minusMinutes(5).formatAsRelative(now))
        assertEquals("2h ago", now.minusHours(2).formatAsRelative(now))
        assertEquals("6d ago", now.minusDays(6).formatAsRelative(now))
        assertEquals("2 Apr 2026", now.minusDays(7).formatAsRelative(now))
    }

    @Test
    fun `an instant reads the same as the zoned time it is`() {
        val instant: Instant = now.minusHours(3).toInstant()
        assertEquals("3h ago", instant.formatAsRelative(now.toInstant()))
    }

    @Test
    fun `an expiry is said forward`() {
        assertEquals("in 7 days", now.plusDays(7).formatAsExpiry(now))
        assertEquals("in 2 days", now.plusDays(2).formatAsExpiry(now))
        assertEquals("tomorrow", now.plusDays(1).plusHours(1).formatAsExpiry(now))
        assertEquals("in 2 hours", now.plusHours(2).formatAsExpiry(now))
        assertEquals("in 1 hour", now.plusHours(1).formatAsExpiry(now))
        assertEquals("in 30 minutes", now.plusMinutes(30).formatAsExpiry(now))
        assertEquals("in 1 minute", now.plusMinutes(1).formatAsExpiry(now))
        assertEquals("today", now.plusSeconds(10).formatAsExpiry(now))
        assertEquals("now", now.minusSeconds(1).formatAsExpiry(now))
    }
}
