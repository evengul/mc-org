package app.mcorg.webhook

import app.mcorg.config.OUTBOUND_DELIVERY_IDS
import app.mcorg.config.OutboundHttp
import app.mcorg.logging.describeWithoutMessages
import app.mcorg.pipeline.Result
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory

/**
 * Drains the `webhook_deliveries` outbox: each [pollOnce] picks up all due rows, groups them by
 * subscription, and delivers each subscription's batch concurrently as one signed POST. Whatever
 * span the caller's loop leaves between two [pollOnce] calls is the batching window — events that
 * accrue in that span for the same subscription coalesce into a single payload (see
 * [WebhookPayload]).
 *
 * Delivery outcome drives both the outbox row and subscription health:
 *  - success → rows marked `DELIVERED`, the subscription's failure streak reset;
 *  - failure → rows rescheduled with backoff (immediate → 30s → 5min) or marked `FAILED` after
 *    [MAX_ATTEMPTS]; the subscription's failure streak bumped, auto-deactivating it at
 *    [DEACTIVATE_THRESHOLD] consecutive failures.
 *
 * There is no fixed heartbeat: [awaitNextWake] is the wake/park mechanism [run] uses between calls
 * to [pollOnce], so an idle app issues zero `webhook_deliveries` queries and can autosuspend.
 * `configureWebhooks` starts [run] and cancels it against the Ktor lifecycle. Apart from the shared
 * [client], the poller holds the cleanup throttle and the failure backoff below, both of which
 * assume **one** loop: two loops on one poller would back each other off and reset each other.
 * Make a poller per loop.
 *
 * [client] defaults to [OutboundHttp.webhook] — 5s timeouts and no transport retry, because the
 * outbox below is the retry. Why that is a separate client from the API one is written on
 * [OutboundHttp]; the parameter exists so a test can hand in a client of its own.
 *
 * [mayDeliver] decides, per batch, whether this app may post to the subscription at all — see
 * [WebhookDeliveryScope] for why a non-production app must not. A batch it refuses is failed without
 * a request and without counting against the subscription's health.
 *
 * **Pacing (MCO-427).** Two rules keep a failing database from turning the loop into a hot spin,
 * which is also the shape that keeps Neon from autosuspending:
 *  - no timed wake comes sooner than [minWakeDelayMs] after the last cycle, whatever the outbox
 *    says is due. A due row the claim does not return (locked by another poller, or a predicate
 *    the two queries disagree on) would otherwise be re-polled as fast as the query runs;
 *  - a cycle in which the claim or the wake lookup failed waits [failureBackoffMs] instead, which
 *    doubles with each consecutive failed cycle up to [maxFailureBackoffMs], and ignores enqueue
 *    signals meanwhile (they stay buffered). One cycle that succeeds resets it.
 *
 * The two delays are constructor parameters only so a test can run the loop in milliseconds.
 */
class WebhookDeliveryPoller(
    private val client: HttpClient = OutboundHttp.webhook,
    private val mayDeliver: (DueDelivery) -> Boolean = WebhookDeliveryScope::allowsFromConfig,
    private val minWakeDelayMs: Long = MIN_WAKE_DELAY_MS,
    private val maxFailureBackoffMs: Long = MAX_FAILURE_BACKOFF_MS,
) {
    private val logger = LoggerFactory.getLogger(WebhookDeliveryPoller::class.java)

    // Seeded one full cleanup window (24h) in the past (rather than epoch 0) so both `pollOnce`
    // (cleanup always runs on the very first tick after (re)start) and `awaitNextWake` (a sane,
    // real-clock cleanup deadline even if called before any `pollOnce`) agree on "now" as their
    // reference point.
    @Volatile
    private var lastCleanupAtMs: Long = System.currentTimeMillis() - CLEANUP_INTERVAL_MS

    /**
     * Conflated: at most one pending "wake up" is ever buffered, and a [signalWork] that fires
     * while [pollOnce] is still running (or before anyone is awaiting) is not lost — the next
     * [awaitNextWake] call observes it immediately instead of suspending.
     */
    private val wakeSignal = Channel<Unit>(Channel.CONFLATED)

    /** Set by a cycle that could not reach the outbox; read and cleared by [awaitNextWake]. */
    @Volatile
    private var cycleFailed = false

    /** Failed cycles in a row, for [failureBackoffMs]. Only the polling loop touches it. */
    @Volatile
    private var consecutiveFailedCycles = 0

    /**
     * The polling loop `configureWebhooks` runs: [pollOnce], then [awaitNextWake], until cancelled.
     * A cycle that throws, in either half, backs off like a failed query does rather than ending
     * the loop: nothing restarts it, so a loop that exits stops webhook delivery until the next
     * deploy.
     */
    suspend fun run() {
        while (currentCoroutineContext().isActive) {
            try {
                pollOnce(System.currentTimeMillis())
                awaitNextWake()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Frames without messages: a JDBC or serialization message can carry row data
                // (documentation/logging.md), but a bug in the loop still needs a file and a line.
                logger.error("Webhook poll cycle failed\n{}", e.describeWithoutMessages())
                backOff()
            }
        }
    }

    /**
     * Wake the poll loop promptly. Called by [WebhookFanoutConsumer] right after it enqueues an
     * outbox row, so an active subscription is delivered to without waiting for a scheduled wake.
     * Never suspends — safe to call from any coroutine.
     */
    fun signalWork() {
        wakeSignal.trySend(Unit)
    }

    /** One poll cycle: deliver every due batch, then run cleanup if the throttle window elapsed. */
    suspend fun pollOnce(nowMs: Long) {
        // Before claiming: retire anything whose lease expired with its retry budget spent. The
        // claim's reclaim arm refuses those rows, so without this sweep they stay IN_FLIGHT
        // forever — never delivered, never pruned, and keeping the poller awake indefinitely
        // because an expiring claim always looks like scheduled work.
        WebhookStore.failAbandonedClaims(MAX_ATTEMPTS)

        val due = when (val claimed = WebhookStore.claimDueDeliveries(MAX_ATTEMPTS)) {
            is Result.Success -> claimed.value
            is Result.Failure -> {
                cycleFailed = true
                emptyList()
            }
        }
        if (due.isNotEmpty()) {
            coroutineScope {
                due.groupBy { it.subscriptionId }
                    .map { (subscriptionId, rows) -> async { deliverBatch(subscriptionId, rows) } }
                    .awaitAll()
            }
        }
        if (nowMs - lastCleanupAtMs >= CLEANUP_INTERVAL_MS) {
            lastCleanupAtMs = nowMs
            WebhookStore.pruneOldDeliveries()
        }
    }

    /**
     * Wait for the next reason to run [pollOnce] again: whichever comes first of
     *  - an enqueue [signalWork] wake,
     *  - the earliest scheduled retry ([WebhookStore.findNextScheduledDeliveryAt]), or
     *  - the cleanup throttle window elapsing (so `pruneOldDeliveries` still runs on a long
     *    interval even while otherwise idle — this is a once-a-day wake, not a heartbeat).
     *
     * When the outbox holds no pending row at all, this parks on [wakeSignal] for up to
     * [CLEANUP_INTERVAL_MS] and issues no `webhook_deliveries` query in the meantime, letting the
     * database autosuspend.
     *
     * A timed wake is never sooner than [minWakeDelayMs]. If this cycle or the lookup below failed,
     * none of the above applies: it waits out [failureBackoffMs] and nothing else (see the class
     * KDoc).
     */
    suspend fun awaitNextWake(nowMs: Long = System.currentTimeMillis()) {
        // A cycle that already failed does not ask: the answer would be thrown away, and against a
        // database that is down the question costs a connection timeout and another ERROR line.
        if (cycleFailed) return backOff()
        val nextScheduledAtMs = when (val next = WebhookStore.findNextScheduledDeliveryAt()) {
            is Result.Failure -> return backOff()
            is Result.Success -> next.value?.toEpochMilli()
        }
        consecutiveFailedCycles = 0
        val nextCleanupAtMs = lastCleanupAtMs + CLEANUP_INTERVAL_MS
        val wakeAtMs = if (nextScheduledAtMs != null) minOf(nextScheduledAtMs, nextCleanupAtMs) else nextCleanupAtMs
        val delayMs = (wakeAtMs - nowMs).coerceAtLeast(minWakeDelayMs)
        withTimeoutOrNull(delayMs) { wakeSignal.receive() }
    }

    /** Waits out the failure backoff, ignoring enqueue signals; they stay buffered for later. */
    private suspend fun backOff() {
        cycleFailed = false
        consecutiveFailedCycles++
        delay(failureBackoffMs(consecutiveFailedCycles))
    }

    /** [minWakeDelayMs] doubled per failed cycle after the first, capped at [maxFailureBackoffMs]. */
    internal fun failureBackoffMs(failedCycles: Int): Long {
        val doublings = (failedCycles - 1).coerceIn(0, 30)
        return (minWakeDelayMs shl doublings).coerceAtMost(maxFailureBackoffMs)
    }

    private suspend fun deliverBatch(subscriptionId: Int, rows: List<DueDelivery>) {
        val ids = rows.map { it.id }
        if (!mayDeliver(rows.first())) {
            // Failed rather than left PENDING: a row nobody will deliver would otherwise keep
            // findNextScheduledDeliveryAt waking the poller, and the database from autosuspending.
            // Not a subscription failure: the subscription is fine, this app just isn't its sender.
            logger.info("Webhook subscription {} is outside this app's delivery scope; failing {} rows", subscriptionId, ids.size)
            WebhookStore.failOutOfScope(ids, OUT_OF_SCOPE_ERROR)
            return
        }
        val body = WebhookPayload.build(rows.map { it.payload })
        val signature = WebhookSigner.sign(rows.first().secret, body)
        val error = post(rows.first().callbackUrl, body, signature, ids)
        if (error == null) {
            WebhookStore.markDelivered(ids)
            WebhookStore.recordSubscriptionSuccess(subscriptionId)
        } else {
            logger.warn("Webhook delivery to subscription {} failed: {}", subscriptionId, error)
            // In this order: a deactivation fails the subscription's PENDING rows, and this batch
            // is only PENDING again once failOrReschedule has released it.
            WebhookStore.failOrReschedule(ids, MAX_ATTEMPTS, error)
            WebhookStore.recordSubscriptionFailure(subscriptionId, DEACTIVATE_THRESHOLD)
        }
    }

    /**
     * POST the signed body. Returns `null` on a 2xx response, or a short error string otherwise.
     *
     * `X-Seam-Delivery-Ids` gives the receiver a dedup key (MCO-357). The outbox retries up to
     * [MAX_ATTEMPTS] on a 5s timeout, so a receiver that 202s just after that timeout fires has
     * already acted on a delivery we are about to send again — and until now it had no way to
     * recognise the repeat, which is a duplicate Discord message. The ids are the outbox row ids
     * and are stable across retries of the same row.
     *
     * Plural because one POST carries a batch. Sending the list rather than a batch id lets the
     * receiver dedup per row, which stays correct even if a retry re-batches a different set.
     *
     * Deliberately *not* accompanied by `X-Seam-Timestamp` yet. A timestamp is only worth
     * anything for replay protection if it is signed, and `WebhookSigner` currently HMACs the body
     * alone — changing that breaks every existing receiver at the same instant, so it is a
     * coordinated mc-org + seam-discord change rather than something to land unilaterally. This
     * header is safe to add alone precisely because it needs no coordination: an unknown header is
     * ignored, and it defends against *our own* retries rather than against an attacker.
     */
    private suspend fun post(url: String, body: String, signature: String, deliveryIds: List<Long>): String? = try {
        val response = client.post(url) {
            contentType(ContentType.Application.Json)
            header(HttpHeaders.UserAgent, OutboundHttp.USER_AGENT)
            header(WebhookSigner.HEADER, signature)
            header(DELIVERY_IDS_HEADER, deliveryIds.joinToString(","))
            attributes.put(OUTBOUND_DELIVERY_IDS, deliveryIds)
            setBody(body)
        }
        if (response.status.isSuccess()) null else "HTTP ${response.status.value}"
    } catch (e: CancellationException) {
        // Rethrow rather than report. kotlinx's CancellationException extends
        // IllegalStateException and so is caught by `Exception` below — which meant a SIGTERM
        // mid-batch was recorded as a *delivery failure*: it burned one of MAX_ATTEMPTS and
        // incremented the subscription's consecutive_failures toward the 10-failure
        // auto-deactivation, for a delivery that may well have reached the receiver. A run of
        // deploys with no successful delivery in between could silently deactivate a working
        // subscription.
        throw e
    } catch (e: Exception) {
        e.message ?: e::class.simpleName ?: "delivery error"
    }

    companion object {
        /** Comma-separated outbox row ids in this POST, so a receiver can suppress a repeat. */
        const val DELIVERY_IDS_HEADER = "X-Seam-Delivery-Ids"
        const val MAX_ATTEMPTS = 3
        const val DEACTIVATE_THRESHOLD = 10
        const val CLEANUP_INTERVAL_MS = 86_400_000L // 24 hours
        /** The floor under every timed wake (MCO-427). A webhook a second late costs nothing. */
        const val MIN_WAKE_DELAY_MS = 1_000L
        /** The ceiling on the failure backoff: a database that is down is retried every 5 minutes. */
        const val MAX_FAILURE_BACKOFF_MS = 300_000L
        const val OUT_OF_SCOPE_ERROR = "Not delivered: outside this environment's delivery scope (not production, " +
            "and the subscription's callback or secret is not this app's SEAM_DISCORD_URL / SEAM_WEBHOOK_SHARED_SECRET)"
    }
}
