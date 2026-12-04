package app.mcorg.presentation.templated.utils

import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The one way the app writes a moment (MCO-616): relative for recency ("just now", "2h ago",
 * "in 3 days"), and "4 Dec 2026" for a date. There used to be four formats from eight formatters,
 * so the same invitation expired "in 3 days" on the Worlds page and "04/12/2026" in settings.
 *
 * Every function takes `now`, so a test can pin it.
 */
private val DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)

/** Past a week a relative age stops being easier to read than the date. */
private val RELATIVE_HORIZON: Duration = Duration.ofDays(7)

/** "4 Dec 2026". */
fun ZonedDateTime.formatAsDate(): String = format(DATE)

/** "4 Dec 2026", read in UTC. */
fun Instant.formatAsDate(): String = atZone(ZoneOffset.UTC).formatAsDate()

/** "just now", "5m ago", "2h ago", "3d ago", then the date from a week on. */
fun ZonedDateTime.formatAsRelative(now: ZonedDateTime = ZonedDateTime.now(zone)): String =
    toInstant().formatAsRelative(now.toInstant())

/** "just now", "5m ago", "2h ago", "3d ago", then the date from a week on. */
fun Instant.formatAsRelative(now: Instant = Instant.now()): String {
    val age = Duration.between(this, now)
    return when {
        age >= RELATIVE_HORIZON -> formatAsDate()
        age.toDays() > 0 -> "${age.toDays()}d ago"
        age.toHours() > 0 -> "${age.toHours()}h ago"
        age.toMinutes() > 0 -> "${age.toMinutes()}m ago"
        else -> "just now"
    }
}

/** When something runs out, said forward: "in 3 days", "tomorrow", "in 1 hour", "now". */
fun ZonedDateTime.formatAsExpiry(now: ZonedDateTime = ZonedDateTime.now(zone)): String {
    val duration = Duration.between(now, this)
    if (duration.isZero || duration.isNegative) return "now"

    val days = duration.toDays()
    val hours = duration.toHours()
    val minutes = duration.toMinutes()

    return when {
        days >= 2 -> "in $days days"
        days == 1L -> "tomorrow"
        hours >= 2 -> "in $hours hours"
        hours == 1L -> "in 1 hour"
        minutes >= 2 -> "in $minutes minutes"
        minutes == 1L -> "in 1 minute"
        else -> "today"
    }
}
