package app.mcorg.pipeline.minecraftfiles

import app.mcorg.config.MojangLauncherMetaApiConfig
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.failure.AppFailure
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** MCO-425. The server.jar loop stops on the first throttle instead of walking into it again. */
class ProcessUntilThrottledTest {

    private fun run(outcomes: Map<String, Result<AppFailure, Unit>>): Pair<List<String>, List<String>> {
        val processed = mutableListOf<String>()
        val throttledAt = mutableListOf<String>()
        runBlocking {
            processUntilThrottled(listOf("a", "b", "c"), onThrottle = { throttledAt += it }) { item ->
                processed += item
                outcomes[item] ?: Result.success()
            }
        }
        return processed to throttledAt
    }

    @Test
    fun `a 429 stops the loop after that item`() {
        val (processed, throttledAt) = run(mapOf("b" to Result.failure(AppFailure.ApiError.HttpError(429))))

        assertEquals(listOf("a", "b"), processed)
        assertEquals(listOf("b"), throttledAt)
    }

    @Test
    fun `a refusal by the closed gate stops it too`() {
        val (processed, _) = run(mapOf("a" to Result.failure(AppFailure.ApiError.RateLimitExceeded)))

        assertEquals(listOf("a"), processed)
    }

    @Test
    fun `any other failure does not stop it`() {
        // A 404 or a checksum mismatch is about that one jar; the others are still worth fetching.
        val (processed, throttledAt) = run(
            mapOf(
                "a" to Result.failure(AppFailure.ApiError.HttpError(503)),
                "b" to Result.failure(AppFailure.ApiError.ChecksumMismatch(expected = "x", actual = "y")),
            )
        )

        assertEquals(listOf("a", "b", "c"), processed)
        assertTrue(throttledAt.isEmpty())
    }

    @Test
    fun `piston-meta is the one config whose 429 closes the gate for every caller`() {
        assertTrue(MojangLauncherMetaApiConfig.gatesOnTooManyRequests)
    }
}
