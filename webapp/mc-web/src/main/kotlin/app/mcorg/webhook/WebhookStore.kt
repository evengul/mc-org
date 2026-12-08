package app.mcorg.webhook

import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.failure.AppFailure
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import java.time.Instant

/**
 * All database access for webhook subscriptions and the delivery outbox. Used by
 * [WebhookFanoutConsumer] (enqueue) and [WebhookDeliveryPoller] (drain). Every call logs database
 * failures and never throws — webhook delivery is best-effort and must never propagate into the
 * event-bus dispatch or the polling loop that drive it.
 *
 * Most calls then return a safe default. The two the poll loop paces itself on,
 * [claimDueDeliveries] and [findNextScheduledDeliveryAt], return the failure instead (MCO-427): an
 * empty claim and "nothing scheduled" are exactly the answers that are *not* safe to give when the
 * database is failing. The first made the loop spin on the next due row as fast as the database
 * would refuse it; the second parked it for 24 hours with rows still due.
 */
object WebhookStore {
    private val logger = LoggerFactory.getLogger(WebhookStore::class.java)
    private val json = Json
    private val stringListSerializer = ListSerializer(String.serializer())

    /** Active subscriptions for [worldId]. Filter matching ([eventMatchesFilter]) happens in-app. */
    suspend fun findActiveSubscriptions(worldId: Int): List<WebhookSubscription> {
        val result = DatabaseSteps.query<Unit, List<WebhookSubscription>>(
            sql = SafeSQL.select(
                """
                SELECT id, world_id, callback_url, secret, event_filter::text AS event_filter, consecutive_failures
                FROM webhook_subscriptions
                WHERE world_id = ? AND active = true
                """.trimIndent()
            ),
            parameterSetter = { statement, _ -> statement.setInt(1, worldId) },
            resultMapper = { rs ->
                buildList {
                    while (rs.next()) {
                        add(
                            WebhookSubscription(
                                id = rs.getInt("id"),
                                worldId = rs.getInt("world_id"),
                                callbackUrl = rs.getString("callback_url"),
                                secret = rs.getString("secret"),
                                eventFilter = parseFilter(rs.getString("event_filter")),
                                active = true,
                                consecutiveFailures = rs.getInt("consecutive_failures"),
                            )
                        )
                    }
                }
            },
        ).process(Unit)
        return result.orEmpty("findActiveSubscriptions(world=$worldId)")
    }

    /** Append one outbox row (status PENDING, due immediately) for [subscriptionId]. */
    suspend fun enqueueDelivery(subscriptionId: Int, eventType: String, payload: String) {
        DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                """
                INSERT INTO webhook_deliveries (subscription_id, event_type, payload)
                VALUES (?, ?, ?::jsonb)
                """.trimIndent()
            ),
            parameterSetter = { statement, _ ->
                statement.setInt(1, subscriptionId)
                statement.setString(2, eventType)
                statement.setString(3, payload)
            },
        ).process(Unit).logIfFailed("enqueueDelivery(sub=$subscriptionId, $eventType)")
    }

    /**
     * How long a claim is honoured before another poller may take the row back.
     *
     * Comfortably longer than a delivery attempt — the HTTP client's request timeout is 5s — so a
     * slow-but-alive delivery is never stolen mid-flight. Short enough that a machine killed
     * between claiming and delivering does not strand its rows for long.
     */
    private const val CLAIM_LEASE_MINUTES = 5

    /** `last_error` of a row failed because its subscription switched itself off. */
    const val DEACTIVATED_ERROR = "Subscription deactivated"

    /**
     * Atomically claims up to [limit] due rows and returns them, oldest first and grouped by
     * subscription. Joined with the subscription's callback URL + secret so the poller has
     * everything it needs from one statement.
     *
     * This replaced a plain SELECT (MCO-357). The row used to be mutated only *after* the HTTP
     * POST returned, so two pollers scanning concurrently would both see the same rows and both
     * deliver them. `fly.toml` runs one machine today, but `auto_start_machines = true`, and the
     * duplicate would appear only in production and only under scale-out.
     *
     * Written as `UPDATE ... FROM (SELECT ... FOR UPDATE SKIP LOCKED) ... RETURNING` rather than a
     * transaction held open across the delivery. That distinction matters: holding row locks and a
     * pooled connection for the duration of a 5s HTTP call is how a handful of slow endpoints
     * exhaust the pool. Here the lock lives only for the claim, and `IN_FLIGHT` carries the
     * exclusion afterwards.
     *
     * `SKIP LOCKED` means a second poller racing on the same rows takes the *next* ones instead of
     * blocking behind the first.
     */
    suspend fun claimDueDeliveries(
        maxAttempts: Int,
        limit: Int = 200,
    ): Result<AppFailure.DatabaseError, List<DueDelivery>> {
        val result = DatabaseSteps.query<Unit, List<DueDelivery>>(
            sql = SafeSQL.with(
                """
                WITH claimed AS (
                    UPDATE webhook_deliveries d
                    SET status = 'IN_FLIGHT',
                        claimed_at = CURRENT_TIMESTAMP,
                        updated_at = CURRENT_TIMESTAMP,
                        -- A reclaim spends an attempt. Without this the retry budget is only ever
                        -- charged by failOrReschedule, which by definition does not run when the
                        -- poller dies — so a row that strands repeatedly was redelivered forever
                        -- while attempts stayed at 0. See the reclaim predicate below.
                        attempts = CASE WHEN d.status = 'IN_FLIGHT' THEN d.attempts + 1 ELSE d.attempts END
                    FROM (
                        SELECT d2.id
                        FROM webhook_deliveries d2
                        JOIN webhook_subscriptions s2 ON s2.id = d2.subscription_id
                        WHERE s2.active = true
                          AND (
                            (d2.status = 'PENDING' AND d2.next_attempt_at <= CURRENT_TIMESTAMP)
                            -- Reclaim: a poller that died mid-delivery left these behind, and
                            -- nobody else will ever come back for them.
                            --
                            -- Bounded by attempts, because the failure this recovers from is not
                            -- always transient. If the row strands because markDelivered itself
                            -- keeps failing — a database error after a successful POST, which is
                            -- swallowed — then an unbounded reclaim redelivers the same webhook
                            -- every lease period forever, and the row is never eligible for
                            -- pruning either. failAbandonedClaims retires whatever exceeds this.
                            OR (d2.status = 'IN_FLIGHT'
                                AND d2.attempts < ?
                                AND d2.claimed_at < CURRENT_TIMESTAMP - INTERVAL '$CLAIM_LEASE_MINUTES minutes')
                          )
                        ORDER BY d2.subscription_id, d2.created_at, d2.id
                        LIMIT ?
                        FOR UPDATE OF d2 SKIP LOCKED
                    ) sel
                    WHERE d.id = sel.id
                    RETURNING d.id, d.subscription_id, d.event_type, d.payload::text AS payload, d.attempts
                )
                SELECT c.id, c.subscription_id, c.event_type, c.payload, c.attempts,
                       s.callback_url, s.secret
                FROM claimed c
                JOIN webhook_subscriptions s ON s.id = c.subscription_id
                ORDER BY c.subscription_id, c.id
                """.trimIndent()
            ),
            parameterSetter = { statement, _ ->
                statement.setInt(1, maxAttempts)
                statement.setInt(2, limit)
            },
            resultMapper = { rs ->
                buildList {
                    while (rs.next()) {
                        add(
                            DueDelivery(
                                id = rs.getLong("id"),
                                subscriptionId = rs.getInt("subscription_id"),
                                callbackUrl = rs.getString("callback_url"),
                                secret = rs.getString("secret"),
                                eventType = rs.getString("event_type"),
                                payload = rs.getString("payload"),
                                attempts = rs.getInt("attempts"),
                            )
                        )
                    }
                }
            },
        ).process(Unit)
        return result.logged("claimDueDeliveries")
    }

    /**
     * Mark a batch delivered.
     *
     * `status = 'IN_FLIGHT'` in the WHERE clause is a fence, not a tidiness check. The lease
     * expiring lets another poller take the row, but on its own it does not stop the *original*
     * poller from still writing an outcome afterwards — so a stalled poller could overwrite a row
     * that had since been reclaimed, redelivered and finished by someone else. Guarding on the
     * status the writer believes it holds makes a superseded write a no-op instead.
     */
    suspend fun markDelivered(ids: List<Long>) {
        if (ids.isEmpty()) return
        DatabaseSteps.update<Unit>(
            sql = SafeSQL.update(
                """
                UPDATE webhook_deliveries
                SET status = 'DELIVERED', delivered_at = CURRENT_TIMESTAMP, updated_at = CURRENT_TIMESTAMP,
                    last_error = NULL, claimed_at = NULL
                WHERE id = ANY(?) AND status = 'IN_FLIGHT'
                """.trimIndent()
            ),
            parameterSetter = { statement, _ ->
                statement.setArray(1, statement.connection.createArrayOf("bigint", ids.toTypedArray()))
            },
        ).process(Unit).logIfFailed("markDelivered(${ids.size})")
    }

    /**
     * Account for a failed batch: bump each row's attempt count, then either reschedule it
     * (PENDING) with backoff or give up (FAILED) once it has used all [maxAttempts]. Backoff keys
     * off each row's own attempt count, so a freshly-enqueued row batched alongside an
     * already-retried one still gets the full retry budget.
     */
    suspend fun failOrReschedule(ids: List<Long>, maxAttempts: Int, error: String) {
        if (ids.isEmpty()) return
        DatabaseSteps.update<Unit>(
            sql = SafeSQL.update(
                """
                UPDATE webhook_deliveries
                SET attempts = attempts + 1,
                    last_error = ?,
                    updated_at = CURRENT_TIMESTAMP,
                    -- Releases the claim: the row is either retryable by anyone or finished.
                    claimed_at = NULL,
                    status = CASE WHEN attempts + 1 >= ? THEN 'FAILED' ELSE 'PENDING' END,
                    next_attempt_at = CASE
                        WHEN attempts + 1 >= ? THEN next_attempt_at
                        WHEN attempts + 1 = 1 THEN CURRENT_TIMESTAMP + INTERVAL '30 seconds'
                        ELSE CURRENT_TIMESTAMP + INTERVAL '5 minutes'
                    END
                WHERE id = ANY(?) AND status = 'IN_FLIGHT'
                """.trimIndent()
            ),
            parameterSetter = { statement, _ ->
                statement.setString(1, error.take(1000))
                statement.setInt(2, maxAttempts)
                statement.setInt(3, maxAttempts)
                statement.setArray(4, statement.connection.createArrayOf("bigint", ids.toTypedArray()))
            },
        ).process(Unit).logIfFailed("failOrReschedule(${ids.size})")
    }

    /**
     * Retire a claimed batch this app must not deliver ([WebhookDeliveryScope]). No request was made,
     * so the refusal charges no attempt (a reclaimed row keeps the one its claim charged). Terminal,
     * so pruning sweeps it like any other failed row.
     */
    suspend fun failOutOfScope(ids: List<Long>, error: String) {
        if (ids.isEmpty()) return
        DatabaseSteps.update<Unit>(
            sql = SafeSQL.update(
                """
                UPDATE webhook_deliveries
                SET status = 'FAILED', last_error = ?, claimed_at = NULL, updated_at = CURRENT_TIMESTAMP
                WHERE id = ANY(?) AND status = 'IN_FLIGHT'
                """.trimIndent()
            ),
            parameterSetter = { statement, _ ->
                statement.setString(1, error)
                statement.setArray(2, statement.connection.createArrayOf("bigint", ids.toTypedArray()))
            },
        ).process(Unit).logIfFailed("failOutOfScope(${ids.size})")
    }

    /**
     * Retires claims that expired with their retry budget already spent.
     *
     * The reclaim arm of [claimDueDeliveries] deliberately refuses rows at [maxAttempts], which
     * without this would leave them `IN_FLIGHT` forever: invisible to the claim, and skipped by
     * [pruneOldDeliveries], which only sweeps terminal rows. That is a permanent leak, and worse,
     * it keeps `findNextScheduledDeliveryAt` returning a wake time forever — so the poller never
     * goes quiet and the database never autosuspends, which is the cost failure this project has
     * already paid for once.
     *
     * Returns them to the same terminal state a live poller would have reached after the same
     * number of attempts.
     */
    suspend fun failAbandonedClaims(maxAttempts: Int) {
        DatabaseSteps.update<Unit>(
            sql = SafeSQL.update(
                """
                UPDATE webhook_deliveries
                SET status = 'FAILED',
                    claimed_at = NULL,
                    updated_at = CURRENT_TIMESTAMP,
                    last_error = COALESCE(last_error, 'Abandoned in flight; claim expired with no attempts left')
                WHERE status = 'IN_FLIGHT'
                  AND attempts >= ?
                  AND claimed_at < CURRENT_TIMESTAMP - INTERVAL '$CLAIM_LEASE_MINUTES minutes'
                """.trimIndent()
            ),
            parameterSetter = { statement, _ -> statement.setInt(1, maxAttempts) },
        ).process(Unit).logIfFailed("failAbandonedClaims")
    }

    /** Reset a subscription's failure streak after a successful delivery. */
    suspend fun recordSubscriptionSuccess(subscriptionId: Int) {
        DatabaseSteps.update<Unit>(
            sql = SafeSQL.update(
                """
                UPDATE webhook_subscriptions
                SET consecutive_failures = 0, updated_at = CURRENT_TIMESTAMP
                WHERE id = ? AND consecutive_failures <> 0
                """.trimIndent()
            ),
            parameterSetter = { statement, _ -> statement.setInt(1, subscriptionId) },
        ).process(Unit).logIfFailed("recordSubscriptionSuccess(sub=$subscriptionId)")
    }

    /**
     * Record a failed delivery against a subscription's health, auto-deactivating it once it has
     * [deactivateThreshold] consecutive failures.
     *
     * The moment a subscription switches off is logged once, as a line an Axiom monitor matches
     * (documentation/webhook-contract.md, "Operating the outbox"). RETURNING sees only the new
     * row, so the old `active` is read in the same statement: a subscription switched off by hand in
     * SQL while its delivery was failing is not reported as auto-deactivated. The count keeps
     * one row in the result when the subscription was deleted meanwhile, which is not an error.
     *
     * Switching off also fails everything still queued for the subscription, with
     * [DEACTIVATED_ERROR] (MCO-797). Turning it back on then starts from an empty queue rather than
     * replaying a backlog of stale events, and the rows are pruned like any other failed row instead
     * of sitting `PENDING` forever behind a claim that skips inactive subscriptions. It is the same
     * statement as the deactivation, so no claim can take a row in between: a row a claim locked
     * first is re-read as `IN_FLIGHT` and skipped here, a row locked here first is skipped by the
     * claim's `SKIP LOCKED`, and a claim that starts later sees the subscription inactive. Claims
     * whose lease has expired are failed too, since any poller may already take those back.
     * A live claim is left to its poller, whose outcome write is fenced on `IN_FLIGHT`.
     */
    suspend fun recordSubscriptionFailure(subscriptionId: Int, deactivateThreshold: Int) {
        val deactivated = DatabaseSteps.update<Unit>(
            sql = SafeSQL.with(
                """
                WITH old AS (
                    SELECT id, active FROM webhook_subscriptions WHERE id = ? FOR UPDATE
                ), updated AS (
                    UPDATE webhook_subscriptions s
                    SET consecutive_failures = s.consecutive_failures + 1,
                        active = CASE WHEN s.consecutive_failures + 1 >= ? THEN false ELSE s.active END,
                        updated_at = CURRENT_TIMESTAMP
                    FROM old
                    WHERE s.id = old.id
                    RETURNING s.id, old.active AS was_active, s.active AS is_active
                ), retired AS (
                    -- Runs although the SELECT below never reads it: Postgres executes every
                    -- data-modifying CTE exactly once.
                    UPDATE webhook_deliveries d
                    SET status = 'FAILED', last_error = ?, claimed_at = NULL, updated_at = CURRENT_TIMESTAMP
                    FROM updated u
                    WHERE d.subscription_id = u.id
                      AND u.was_active AND NOT u.is_active
                      AND (d.status = 'PENDING'
                           OR (d.status = 'IN_FLIGHT'
                               AND d.claimed_at < CURRENT_TIMESTAMP - INTERVAL '$CLAIM_LEASE_MINUTES minutes'))
                    RETURNING d.id
                )
                SELECT (COUNT(*) FILTER (WHERE was_active AND NOT is_active))::int FROM updated
                """.trimIndent()
            ),
            parameterSetter = { statement, _ ->
                statement.setInt(1, subscriptionId)
                statement.setInt(2, deactivateThreshold)
                statement.setString(3, DEACTIVATED_ERROR)
            },
        ).process(Unit).logged("recordSubscriptionFailure(sub=$subscriptionId)")
        if (deactivated is Result.Success && deactivated.value > 0) {
            logger.info(
                "Webhook subscription {} auto-deactivated after {} consecutive failures",
                subscriptionId,
                deactivateThreshold,
            )
        }
    }

    /**
     * Earliest `next_attempt_at` among PENDING rows whose subscription is still active, or `null`
     * if the outbox holds no such row. Drives [WebhookDeliveryPoller]'s timed wait: when this is
     * `null` the loop parks on the enqueue signal indefinitely (zero `webhook_deliveries` queries)
     * instead of polling on a fixed heartbeat.
     *
     * A failure is returned, not read as `null`: `null` means "park until signalled", which is the
     * wrong answer when the database simply could not say (MCO-427).
     */
    suspend fun findNextScheduledDeliveryAt(): Result<AppFailure.DatabaseError, Instant?> {
        val result = DatabaseSteps.query<Unit, Instant?>(
            sql = SafeSQL.select(
                """
                SELECT MIN(due) AS next_attempt_at FROM (
                    SELECT d.next_attempt_at AS due
                    FROM webhook_deliveries d
                    JOIN webhook_subscriptions s ON s.id = d.subscription_id
                    WHERE d.status = 'PENDING' AND s.active = true
                    UNION ALL
                    -- Claims expiring counts as scheduled work (MCO-357). Without this arm, a row
                    -- stranded IN_FLIGHT by a poller that died would not wake anything, and would
                    -- sit until the once-a-day cleanup happened past it — a 24 hour delay on a
                    -- webhook instead of a 5 minute one.
                    SELECT d.claimed_at + INTERVAL '$CLAIM_LEASE_MINUTES minutes' AS due
                    FROM webhook_deliveries d
                    JOIN webhook_subscriptions s ON s.id = d.subscription_id
                    WHERE d.status = 'IN_FLIGHT' AND d.claimed_at IS NOT NULL AND s.active = true
                ) scheduled
                """.trimIndent()
            ),
            parameterSetter = { _, _ -> },
            resultMapper = { rs -> if (rs.next()) rs.getTimestamp("next_attempt_at")?.toInstant() else null },
        ).process(Unit)
        return result.logged("findNextScheduledDeliveryAt")
    }

    /**
     * Prune delivered rows older than 7 days and failed rows older than 30 days. The privacy page
     * states both numbers (`PrivacyPage.kt`, MCO-662): change them together.
     */
    suspend fun pruneOldDeliveries() {
        DatabaseSteps.update<Unit>(
            sql = SafeSQL.delete(
                """
                DELETE FROM webhook_deliveries
                WHERE (status = 'DELIVERED' AND delivered_at < CURRENT_TIMESTAMP - INTERVAL '7 days')
                   OR (status = 'FAILED' AND updated_at < CURRENT_TIMESTAMP - INTERVAL '30 days')
                """.trimIndent()
            ),
            parameterSetter = { _, _ -> },
        ).process(Unit).logIfFailed("pruneOldDeliveries")
    }

    private fun parseFilter(raw: String?): List<String> =
        if (raw.isNullOrBlank()) emptyList()
        else runCatching { json.decodeFromString(stringListSerializer, raw) }.getOrElse {
            logger.warn("Unparseable event_filter '{}', treating as empty", raw)
            emptyList()
        }

    private fun <T> Result<*, List<T>>.orEmpty(op: String): List<T> = when (this) {
        is Result.Success -> value
        is Result.Failure -> {
            logger.error("Webhook DB op failed: {} ({})", op, error)
            emptyList()
        }
    }

    private fun <E, S> Result<E, S>.logged(op: String): Result<E, S> = also { logIfFailed(op) }

    private fun Result<*, *>.logIfFailed(op: String) {
        if (this is Result.Failure) logger.error("Webhook DB op failed: {} ({})", op, error)
    }
}
