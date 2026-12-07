package app.mcorg.config

import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** MCO-425. `Retry-After` is delay-seconds or an HTTP-date (RFC 9110 §10.2.3). */
class ParseRetryAfterTest {
    private val now = Instant.parse("2026-12-07T12:00:00Z")

    @Test
    fun `delay-seconds`() = assertEquals(Duration.ofSeconds(120), parseRetryAfter("120", now))

    @Test
    fun `delay-seconds with whitespace`() = assertEquals(Duration.ofSeconds(5), parseRetryAfter(" 5 ", now))

    @Test
    fun `an HTTP-date in the future`() =
        assertEquals(Duration.ofSeconds(90), parseRetryAfter("Mon, 07 Dec 2026 12:01:30 GMT", now))

    @Test
    fun `an HTTP-date in the past reads as zero`() =
        assertEquals(Duration.ZERO, parseRetryAfter("Mon, 07 Dec 2026 11:00:00 GMT", now))

    @Test
    fun `absent, blank, negative and garbage read as null`() {
        assertNull(parseRetryAfter(null, now))
        assertNull(parseRetryAfter("  ", now))
        assertNull(parseRetryAfter("-1", now))
        assertNull(parseRetryAfter("soon", now))
    }
}
