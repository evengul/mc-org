package app.mcorg.presentation.plugins

import app.mcorg.pipeline.RequestCost
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ServerTimingTest {

    @Test
    fun `counts and durations land in the header`() {
        val cost = RequestCost()
        cost.recordDb(statements = 3, nanos = 12_340_000)
        cost.recordDb(statements = 1, nanos = 1_000_000)
        cost.recordDerivation()

        val value = serverTimingValue(cost, now = cost.startNanos + 50_000_000)

        assertContains(value, "db;dur=13.3;desc=\"4 statements\"")
        assertContains(value, "derive;dur=0.0;desc=\"1 derivation\"")
        assertContains(value, "render;dur=")
        assertContains(value, "total;dur=50.0")
    }

    @Test
    fun `engine time excludes database time recorded inside it`() = runBlocking {
        val cost = RequestCost()
        cost.engine {
            cost.recordDb(statements = 1, nanos = 5_000_000_000)
        }
        // The block itself took far less than the 5 s of db time it recorded, so nothing is left.
        assertEquals(0, cost.deriveNanos)
        assertEquals(5_000_000_000, cost.dbNanos)
    }

    @Test
    fun `render is the time after the last database call`() {
        val cost = RequestCost()
        cost.recordDb(statements = 1, nanos = 1_000_000)
        val afterLastQuery = System.nanoTime()

        assertTrue(cost.renderNanos(now = afterLastQuery + 7_000_000) >= 7_000_000)
        assertTrue(cost.renderNanos(now = afterLastQuery + 7_000_000) < 8_000_000)
    }
}
