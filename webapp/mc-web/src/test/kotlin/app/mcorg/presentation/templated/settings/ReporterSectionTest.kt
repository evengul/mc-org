package app.mcorg.presentation.templated.settings

import app.mcorg.api.ReporterTokenRow
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertFalse

/** World settings says when each reporter token expires, and warns before it does (MCO-556). */
class ReporterSectionTest {

    private fun row(expiresIn: Duration) = ReporterTokenRow(
        id = 1,
        worldId = 1,
        name = "Mac Mini",
        createdByName = "Even",
        createdAt = Instant.parse("2026-09-08T07:30:00Z"),
        lastUsedAt = Instant.now().minus(Duration.ofDays(80)),
        reporterVersion = null,
        // An hour of slack so the whole-day count cannot tick over mid-test.
        expiresAt = Instant.now().plus(expiresIn).plus(Duration.ofHours(1)),
    )

    @Test
    fun `every token says when it expires`() {
        val html = renderReporterSectionBody(1, listOf(row(Duration.ofDays(60))))
        assertContains(html, "expires ")
        assertFalse(html.contains("badge--blocked"), "60 days out is not a warning")
    }

    @Test
    fun `a token inside the warning window is flagged`() {
        val html = renderReporterSectionBody(1, listOf(row(Duration.ofDays(5))))
        assertContains(html, "Expires in 5 days")
        assertContains(html, "badge--blocked")
    }
}
