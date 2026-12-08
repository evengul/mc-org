package app.mcorg.presentation.security

import java.time.Duration
import java.time.Instant

/**
 * How long a session lasts (MCO-638). Written down in `docs-architecture` → "Sessions".
 *
 * A session token expires [IDLE_TIMEOUT] after it was minted, but never later than [ABSOLUTE_CAP]
 * after the sign-in it descends from (`auth_time`). A request that arrives with a token older than
 * [REFRESH_AFTER] gets a new one, so someone who uses Seam keeps their session, at most one cookie
 * write a day, until the cap sends them through the Microsoft sign-in again.
 *
 * Because the refresh only happens once the token is a day old, the idle timeout as a person
 * experiences it is between 6 and 7 days without a request.
 */
object SessionPolicy {
    val IDLE_TIMEOUT: Duration = Duration.ofDays(7)
    val ABSOLUTE_CAP: Duration = Duration.ofDays(30)
    val REFRESH_AFTER: Duration = Duration.ofHours(24)

    /** When a token minted at [now] for a sign-in at [authTime] expires. */
    fun expiresAt(authTime: Instant, now: Instant): Instant =
        minOf(now.plus(IDLE_TIMEOUT), authTime.plus(ABSOLUTE_CAP))

    /** Whether a token minted at [issuedAt] is old enough to be replaced on this request. */
    fun refreshDue(issuedAt: Instant, now: Instant): Boolean = !issuedAt.plus(REFRESH_AFTER).isAfter(now)
}
