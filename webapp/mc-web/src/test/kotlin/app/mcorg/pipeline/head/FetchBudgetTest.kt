package app.mcorg.pipeline.head

import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FetchBudgetTest {
    private val t0 = Instant.parse("2026-12-01T12:00:00Z")

    @Test
    fun `downloads past the limit are refused until the window has passed`() {
        val budget = FetchBudget(limit = 2, window = Duration.ofMinutes(2))

        assertTrue(budget.tryAcquire(t0))
        assertTrue(budget.tryAcquire(t0.plusSeconds(30)))
        assertFalse(budget.tryAcquire(t0.plusSeconds(60)), "over the limit inside the window")
        assertFalse(budget.tryAcquire(t0.plusSeconds(119)), "the first one is still inside the window")
        assertTrue(budget.tryAcquire(t0.plusSeconds(120)), "the first has aged out exactly at the window")
        assertFalse(budget.tryAcquire(t0.plusSeconds(121)), "and the refused calls took nothing")
        assertTrue(budget.tryAcquire(t0.plusSeconds(151)), "the second has aged out")
    }
}
