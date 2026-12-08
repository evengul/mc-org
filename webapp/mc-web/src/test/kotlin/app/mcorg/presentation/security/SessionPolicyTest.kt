package app.mcorg.presentation.security

import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SessionPolicyTest {
    private val now = Instant.parse("2026-12-08T12:00:00Z")

    @Test
    fun `a token expires a week after it was minted while the cap is further away`() {
        assertEquals(now.plus(Duration.ofDays(7)), SessionPolicy.expiresAt(authTime = now.minus(Duration.ofDays(10)), now = now))
    }

    @Test
    fun `a token never outlives thirty days from sign-in`() {
        val authTime = now.minus(Duration.ofDays(27))
        assertEquals(authTime.plus(Duration.ofDays(30)), SessionPolicy.expiresAt(authTime, now))
    }

    @Test
    fun `a refresh is due once the token is a day old, not before`() {
        assertFalse(SessionPolicy.refreshDue(issuedAt = now.minus(Duration.ofHours(23)), now = now))
        assertTrue(SessionPolicy.refreshDue(issuedAt = now.minus(Duration.ofHours(24)), now = now))
    }
}
