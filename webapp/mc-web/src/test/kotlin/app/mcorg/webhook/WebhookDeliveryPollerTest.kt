package app.mcorg.webhook

import app.mcorg.pipeline.Result
import app.mcorg.pipeline.failure.AppFailure
import io.mockk.coEvery
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Unit tests for the wake/park mechanism in [WebhookDeliveryPoller.awaitNextWake] and
 * [WebhookDeliveryPoller.signalWork] — the event-driven replacement for the old fixed 5s heartbeat
 * (MCO-251). [WebhookStore] is mocked throughout so these run without a database; the persisted
 * semantics of [WebhookStore.findNextScheduledDeliveryAt] itself are covered by the `database`-tagged
 * tests in [WebhookDeliveryIT].
 *
 * Timing notes: the `nowMs` fed into [WebhookDeliveryPoller.awaitNextWake] is always an explicit,
 * fixed value (never re-sampled), so the *delay it computes* is deterministic regardless of how much
 * wall-clock time actually elapses while the test sets up its mocks. Elapsed *test* time is measured
 * with [System.nanoTime] rather than [System.currentTimeMillis] so assertions can't be fooled by a
 * wall-clock adjustment (NTP, etc.) making a measurement look negative; bounds are kept generous to
 * tolerate CI/database-tier scheduling jitter.
 */
class WebhookDeliveryPollerTest {

    private val poller = WebhookDeliveryPoller()

    @BeforeEach
    fun setup() {
        mockkObject(WebhookStore)
        coEvery { WebhookStore.pruneOldDeliveries() } returns Unit
        // Added to pollOnce under MCO-326 without a mock here, so every test was reaching for a real
        // database through it. Since MCO-551 that call runs on Dispatchers.IO and no longer blocks the
        // runBlocking thread, which is what had been (accidentally) serialising the idle-loop test.
        coEvery { WebhookStore.failAbandonedClaims(any()) } returns Unit
        coEvery { WebhookStore.claimDueDeliveries(any(), any()) } returns Result.Success(emptyList())
    }

    @AfterEach
    fun tearDown() {
        unmockkObject(WebhookStore)
    }

    /**
     * Real usage (`configureWebhooks`) always calls [WebhookDeliveryPoller.pollOnce] once before the
     * first [WebhookDeliveryPoller.awaitNextWake] — and that first `pollOnce` is what establishes a
     * real-clock cleanup deadline. Seed that here so tests that exercise `awaitNextWake` in isolation
     * match the loop's actual calling contract instead of racing the poller's just-constructed state.
     */
    private suspend fun primeCleanupClock() = poller.pollOnce(System.currentTimeMillis())

    private fun elapsedMs(startNanos: Long): Long = (System.nanoTime() - startNanos) / 1_000_000

    @Test
    fun `signalWork wakes an already-parked awaitNextWake almost immediately`() = runBlocking {
        primeCleanupClock()
        // Nothing scheduled: absent a signal, awaitNextWake would otherwise wait out the (~24h)
        // cleanup deadline, so a fast wake here can only be explained by the signal.
        coEvery { WebhookStore.findNextScheduledDeliveryAt() } returns Result.Success(null)

        val nowMs = System.currentTimeMillis()
        val startNanos = System.nanoTime()
        val wake = async { poller.awaitNextWake(nowMs) }
        delay(20) // let awaitNextWake start parking before we signal
        poller.signalWork()

        withTimeout(10_000) { wake.await() }
        val elapsed = elapsedMs(startNanos)
        assertTrue(elapsed < 5_000, "expected a wake far short of the ~24h cleanup deadline, took ${elapsed}ms")
    }

    @Test
    fun `a signal sent before awaitNextWake is called is not lost`() = runBlocking {
        primeCleanupClock()
        coEvery { WebhookStore.findNextScheduledDeliveryAt() } returns Result.Success(null)

        // Simulates the race: the enqueue signal fires while pollOnce is still running, i.e.
        // strictly before the loop ever calls awaitNextWake.
        poller.signalWork()

        val nowMs = System.currentTimeMillis()
        val startNanos = System.nanoTime()
        withTimeout(10_000) { poller.awaitNextWake(nowMs) }
        val elapsed = elapsedMs(startNanos)
        assertTrue(elapsed < 5_000, "buffered signal should resolve well short of the cleanup deadline, took ${elapsed}ms")
    }

    @Test
    fun `awaits until the next scheduled retry when the outbox has future-due work`() = runBlocking {
        primeCleanupClock()
        // nowMs is fixed and fed straight into awaitNextWake, so the delay it computes
        // (scheduledDelayMs) does not depend on how long mock setup itself happens to take.
        val nowMs = System.currentTimeMillis()
        val scheduledDelayMs = 1_300L // above the 1s floor, so the schedule is what decides
        coEvery { WebhookStore.findNextScheduledDeliveryAt() } returns Result.Success(Instant.ofEpochMilli(nowMs + scheduledDelayMs))

        val startNanos = System.nanoTime()
        withTimeout(10_000) { poller.awaitNextWake(nowMs) }
        val elapsed = elapsedMs(startNanos)

        assertTrue(elapsed >= scheduledDelayMs - 50, "should not wake meaningfully before the scheduled retry, took only ${elapsed}ms")
        assertTrue(elapsed < scheduledDelayMs + 5_000, "should wake within a reasonable margin of the scheduled retry, took ${elapsed}ms")
    }

    @Test
    fun `idle loop with an empty outbox issues no further due-delivery polls until signalled`() = runBlocking {
        val dueCalls = AtomicInteger(0)
        coEvery { WebhookStore.claimDueDeliveries(any(), any()) } coAnswers {
            dueCalls.incrementAndGet()
            Result.Success(emptyList())
        }
        // Nothing scheduled and no cleanup due yet: this is the "fully idle" regression guard for
        // the Neon autosuspend fix -- the loop must park rather than spin.
        coEvery { WebhookStore.findNextScheduledDeliveryAt() } returns Result.Success(null)

        val job = launch {
            while (isActive) {
                poller.pollOnce(System.currentTimeMillis())
                poller.awaitNextWake()
            }
        }

        // Let the loop run its first (unavoidable) pollOnce, then sit idle for a while.
        withTimeout(10_000) {
            while (dueCalls.get() < 1) delay(10)
        }
        delay(300)
        assertEquals(1, dueCalls.get(), "idle loop must not re-poll on its own")

        poller.signalWork()
        withTimeout(10_000) {
            while (dueCalls.get() < 2) delay(10)
        }
        assertEquals(2, dueCalls.get(), "a signal must trigger exactly one more poll")

        job.cancel()
    }

    // --- Pacing (MCO-427) ---------------------------------------------------------------------
    //
    // These drive the real loop ([WebhookDeliveryPoller.run]) with a 50ms floor, so a window of a
    // few hundred milliseconds holds a countable number of cycles. Without the floor or the backoff
    // the same window holds thousands.

    private val pacedPoller = WebhookDeliveryPoller(minWakeDelayMs = 50, maxFailureBackoffMs = 10_000)

    /** Runs the paced loop for [windowMs] and returns how many claims it made. */
    private suspend fun claimsIn(windowMs: Long): Int {
        val claims = AtomicInteger(0)
        val claimAnswer = claimAnswer
        coEvery { WebhookStore.claimDueDeliveries(any(), any()) } coAnswers {
            claims.incrementAndGet()
            claimAnswer()
        }
        val job = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch { pacedPoller.run() }
        delay(windowMs)
        job.cancel()
        job.join()
        return claims.get()
    }

    private var claimAnswer: () -> Result<AppFailure.DatabaseError, List<DueDelivery>> = { Result.Success(emptyList()) }

    @Test
    fun `a claim that always fails backs off instead of spinning`() = runBlocking {
        claimAnswer = { Result.Failure(AppFailure.DatabaseError.StatementError) }
        coEvery { WebhookStore.findNextScheduledDeliveryAt() } returns Result.Success(Instant.EPOCH)

        // 50, 100, 200, 400ms between cycles: claims at roughly 0, 50, 150, 350 and 750ms.
        val claims = claimsIn(800)

        assertTrue(claims in 2..6, "expected a handful of claims while backing off, got $claims")
    }

    @Test
    fun `a row that is due but never claimed is re-polled at the floor, not in a spin`() = runBlocking {
        // The claim succeeds and returns nothing while the lookup says a row is long overdue: a row
        // locked by another poller, or one the two queries disagree about.
        claimAnswer = { Result.Success(emptyList()) }
        coEvery { WebhookStore.findNextScheduledDeliveryAt() } returns Result.Success(Instant.EPOCH)

        val claims = claimsIn(500)

        // About ten at a 50ms floor. The bound is loose on purpose: a slow runner only lowers the
        // count, and without the floor the same window holds thousands.
        assertTrue(claims in 2..20, "expected about one claim per 50ms floor, got $claims")
    }

    @Test
    fun `a failed wake lookup retries after the backoff instead of parking for a day`() = runBlocking {
        // Before MCO-427 a failed lookup read as "nothing scheduled", which parks the loop until the
        // next enqueue or the 24h cleanup, with rows still due.
        claimAnswer = { Result.Success(emptyList()) }
        coEvery { WebhookStore.findNextScheduledDeliveryAt() } returns Result.Failure(AppFailure.DatabaseError.ConnectionError)

        val claims = claimsIn(500)

        assertTrue(claims >= 2, "the loop must come back after a failed lookup, got $claims claim(s)")
    }

    @Test
    fun `the failure backoff doubles from the floor and stops at the ceiling`() {
        val poller = WebhookDeliveryPoller(minWakeDelayMs = 1_000, maxFailureBackoffMs = 300_000)
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L), (1..4).map(poller::failureBackoffMs))
        assertEquals(300_000L, poller.failureBackoffMs(10))
        assertEquals(300_000L, poller.failureBackoffMs(1_000))
    }

    @Test
    fun `one good cycle after failures puts the loop back on the normal schedule`() = runBlocking {
        var failuresLeft = 3
        claimAnswer = {
            if (failuresLeft-- > 0) Result.Failure(AppFailure.DatabaseError.StatementError) else Result.Success(emptyList())
        }
        // Nothing scheduled: once healthy, the loop must park on the signal rather than keep the
        // backoff cadence going.
        coEvery { WebhookStore.findNextScheduledDeliveryAt() } returns Result.Success(null)

        // 3 failing claims (0, 50, 150ms), then one that succeeds at ~350ms and parks. Waits for the
        // fourth rather than counting a fixed window, so a slow runner cannot make this flaky.
        val claims = AtomicInteger(0)
        val answer = claimAnswer
        coEvery { WebhookStore.claimDueDeliveries(any(), any()) } coAnswers {
            claims.incrementAndGet()
            answer()
        }
        val job = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch { pacedPoller.run() }
        withTimeout(10_000) { while (claims.get() < 4) delay(10) }
        delay(500) // ten floors' worth: long enough for a loop still on a backoff cadence to show it
        job.cancel()
        job.join()

        assertEquals(4, claims.get(), "after recovering, an idle loop must park, not keep polling")
    }

    @Test
    fun `a lookup that throws backs off instead of ending the loop`() = runBlocking {
        // Nothing restarts the loop, so an exception escaping it would stop webhook delivery until
        // the next deploy. DatabaseSteps catches Exception, so this is a guard against what it does
        // not: a refactor, or a mapper bug.
        claimAnswer = { Result.Success(emptyList()) }
        coEvery { WebhookStore.findNextScheduledDeliveryAt() } throws IllegalStateException("boom")

        val claims = claimsIn(500)

        assertTrue(claims >= 2, "the loop must survive a throwing lookup, got $claims claim(s)")
    }
}
