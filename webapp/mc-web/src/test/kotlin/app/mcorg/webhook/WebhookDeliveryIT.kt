package app.mcorg.webhook

import app.mcorg.config.Database
import app.mcorg.config.OutboundHttp
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.event.ProjectCreated
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.world.CreateWorldInput
import app.mcorg.pipeline.world.CreateWorldStep
import app.mcorg.test.WithUser
import app.mcorg.test.postgres.DatabaseTestExtension
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.github.tomakehurst.wiremock.client.WireMock
import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo
import com.github.tomakehurst.wiremock.junit5.WireMockTest
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.extension.ExtendWith
import org.slf4j.LoggerFactory
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@Tag("database")
@WireMockTest
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class WebhookDeliveryIT : WithUser() {

    private val consumer = WebhookFanoutConsumer()
    // Delivery mechanics only: whether a non-production app may post at all is WebhookDeliveryScopeIT's.
    private val poller = WebhookDeliveryPoller(mayDeliver = { true })

    /**
     * [WebhookStore.findNextScheduledDeliveryAt] scans the whole outbox (by design: one poller
     * loop drains every world's subscriptions), so the new tests that assert on its global
     * null/non-null result need a clean outbox per test -- the pre-existing tests here only ever
     * assert on rows scoped by an explicit id, so this is safe to add without touching them.
     */
    @BeforeEach
    fun cleanWebhookState(): Unit = runBlocking {
        DatabaseSteps.update<Unit>(sql = SafeSQL.delete("DELETE FROM webhook_deliveries"), parameterSetter = { _, _ -> }).process(Unit)
        DatabaseSteps.update<Unit>(sql = SafeSQL.delete("DELETE FROM webhook_subscriptions"), parameterSetter = { _, _ -> }).process(Unit)
        Unit
    }

    @Test
    fun `delivers a matching event as a signed POST and marks it DELIVERED`(wm: WireMockRuntimeInfo) {
        val worldId = createWorld("wh-deliver")
        val secret = "s3cr3t"
        val subId = insertSubscription(worldId, wm.httpBaseUrl + "/hook", secret, """["project_created"]""")
        wm.wireMock.register(WireMock.post("/hook").willReturn(WireMock.aResponse().withStatus(202)))

        fanOutAndPoll(ProjectCreated(worldId, user.id, Instant.now(), 1, "Iron Farm"))

        val requests = wm.wireMock.find(WireMock.postRequestedFor(WireMock.urlEqualTo("/hook")))
        assertEquals(1, requests.size, "expected exactly one delivery POST")
        val body = requests[0].bodyAsString
        assertEquals("project_created", Json.parseToJsonElement(body).jsonObject["event_type"]!!.jsonPrimitive.content)
        // Signature is computed over the exact bytes POSTed.
        assertEquals(WebhookSigner.sign(secret, body), requests[0].getHeader(WebhookSigner.HEADER))
        // Every outbound path identifies itself the same way (MCO-552).
        assertEquals(OutboundHttp.USER_AGENT, requests[0].getHeader("User-Agent"))

        assertEquals("DELIVERED" to 0, deliveryStatus(subId))
    }

    @Test
    fun `does not deliver events that do not match the subscription filter`(wm: WireMockRuntimeInfo) {
        val worldId = createWorld("wh-filter")
        insertSubscription(worldId, wm.httpBaseUrl + "/hook", "x", """["task_toggled"]""")
        wm.wireMock.register(WireMock.post("/hook").willReturn(WireMock.aResponse().withStatus(202)))

        fanOutAndPoll(ProjectCreated(worldId, user.id, Instant.now(), 1, "Iron Farm"))

        assertEquals(0, wm.wireMock.find(WireMock.postRequestedFor(WireMock.urlEqualTo("/hook"))).size)
    }

    @Test
    fun `batches multiple due events for one subscription into a single events array`(wm: WireMockRuntimeInfo) {
        val worldId = createWorld("wh-batch")
        insertSubscription(worldId, wm.httpBaseUrl + "/hook", "x", """["*"]""")
        wm.wireMock.register(WireMock.post("/hook").willReturn(WireMock.aResponse().withStatus(202)))

        runBlocking {
            consumer.handle(ProjectCreated(worldId, user.id, Instant.now(), 1, "A"))
            consumer.handle(ProjectCreated(worldId, user.id, Instant.now(), 2, "B"))
            poller.pollOnce(System.currentTimeMillis())
        }

        val requests = wm.wireMock.find(WireMock.postRequestedFor(WireMock.urlEqualTo("/hook")))
        assertEquals(1, requests.size, "two events to one subscription should coalesce into one POST")
        val events = Json.parseToJsonElement(requests[0].bodyAsString).jsonObject["events"]!!.jsonArray
        assertEquals(2, events.size)
    }

    @Test
    fun `reschedules with an attempt bump and records subscription failure on HTTP error`(wm: WireMockRuntimeInfo) {
        val worldId = createWorld("wh-fail")
        val subId = insertSubscription(worldId, wm.httpBaseUrl + "/hook", "x", """["*"]""")
        wm.wireMock.register(WireMock.post("/hook").willReturn(WireMock.aResponse().withStatus(500)))

        fanOutAndPoll(ProjectCreated(worldId, user.id, Instant.now(), 1, "A"))

        // Exactly one POST: the outbox is the retry, and the webhook client must carry no
        // transport-level retry underneath it (MCO-552) — that would double-deliver on a 5xx and
        // burn attempts the contract promises are spaced 30s and 5min apart.
        assertEquals(1, wm.wireMock.find(WireMock.postRequestedFor(WireMock.urlEqualTo("/hook"))).size)
        // One failed attempt: still PENDING for retry, attempt count bumped.
        assertEquals("PENDING" to 1, deliveryStatus(subId))
        // Subscription health: one consecutive failure, well below the deactivation threshold.
        val (failures, active) = subscriptionHealth(subId)
        assertEquals(1, failures)
        assertTrue(active)
    }

    // --- MCO-793: the moment a subscription switches off is logged, for an Axiom monitor -------

    @Test
    fun `the failure that reaches the threshold logs one deactivation line, with the id and not the URL`(wm: WireMockRuntimeInfo) {
        val worldId = createWorld("wh-deactivate")
        val subId = insertSubscription(worldId, wm.httpBaseUrl + "/hook-secret-path", "x", """["*"]""")
        setConsecutiveFailures(subId, DEACTIVATE_THRESHOLD - 1)
        wm.wireMock.register(WireMock.post("/hook-secret-path").willReturn(WireMock.aResponse().withStatus(500)))

        val lines = capturingStoreLog { fanOutAndPoll(ProjectCreated(worldId, user.id, Instant.now(), 1, "A")) }

        assertEquals(DEACTIVATE_THRESHOLD to false, subscriptionHealth(subId))
        val deactivations = lines.filter { it.startsWith(DEACTIVATED_PREFIX) }
        assertEquals(listOf("$DEACTIVATED_PREFIX$subId auto-deactivated after $DEACTIVATE_THRESHOLD consecutive failures"), deactivations)
        assertTrue(lines.none { it.contains("hook-secret-path") }, "callback URL leaked: $lines")
    }

    @Test
    fun `a failure below the threshold logs no deactivation line`(wm: WireMockRuntimeInfo) {
        val worldId = createWorld("wh-below")
        val subId = insertSubscription(worldId, wm.httpBaseUrl + "/hook", "x", """["*"]""")
        setConsecutiveFailures(subId, DEACTIVATE_THRESHOLD - 2)
        wm.wireMock.register(WireMock.post("/hook").willReturn(WireMock.aResponse().withStatus(500)))

        val lines = capturingStoreLog { fanOutAndPoll(ProjectCreated(worldId, user.id, Instant.now(), 1, "A")) }

        assertEquals(DEACTIVATE_THRESHOLD - 1 to true, subscriptionHealth(subId))
        assertTrue(lines.none { it.startsWith(DEACTIVATED_PREFIX) }, "unexpected deactivation: $lines")
    }

    @Test
    fun `a subscription already switched off is not reported as auto-deactivated`() {
        // Nothing in the app switches a subscription off except this path, but SQL can, mid-delivery.
        val worldId = createWorld("wh-already-off")
        val subId = insertSubscription(worldId, "http://127.0.0.1:9/hook", "x", """["*"]""")
        setConsecutiveFailures(subId, DEACTIVATE_THRESHOLD - 1)
        deactivateSubscription(subId)

        val lines = capturingStoreLog { runBlocking { WebhookStore.recordSubscriptionFailure(subId, DEACTIVATE_THRESHOLD) } }

        assertEquals(DEACTIVATE_THRESHOLD to false, subscriptionHealth(subId))
        assertTrue(lines.none { it.startsWith(DEACTIVATED_PREFIX) }, "unexpected deactivation: $lines")
    }

    @Test
    fun `a failure recorded against a deleted subscription is not a database error`() {
        val lines = capturingStoreLog { runBlocking { WebhookStore.recordSubscriptionFailure(Int.MAX_VALUE, DEACTIVATE_THRESHOLD) } }

        assertTrue(lines.isEmpty(), "expected no log lines: $lines")
    }

    // --- MCO-797: deactivation fails the queue, so reviving replays nothing ---------------------

    @Test
    fun `the deactivating failure fails the subscription's queue, and reviving it delivers nothing old`(wm: WireMockRuntimeInfo) {
        val worldId = createWorld("wh-retire")
        val subId = insertSubscription(worldId, wm.httpBaseUrl + "/hook", "x", """["*"]""")
        val otherId = insertSubscription(worldId, wm.httpBaseUrl + "/other", "x", """["*"]""")
        val dueNow = insertDelivery(subId)
        val backingOff = insertDelivery(subId).also { setNextAttemptAt(it, Instant.now().plusSeconds(300)) }
        val staleClaim = insertDelivery(subId).also { markInFlight(it); ageClaim(it, 10) }
        val liveClaim = insertDelivery(subId).also { markInFlight(it) }
        val delivered = insertDelivery(subId).also { setStatus(it, "DELIVERED") }
        val otherQueued = List(2) { insertDelivery(otherId) }
        wm.wireMock.register(WireMock.post("/hook").willReturn(WireMock.aResponse().withStatus(202)))
        wm.wireMock.register(WireMock.post("/other").willReturn(WireMock.aResponse().withStatus(202)))

        repeat(DEACTIVATE_THRESHOLD - 1) { runBlocking { WebhookStore.recordSubscriptionFailure(subId, DEACTIVATE_THRESHOLD) } }

        assertEquals(DEACTIVATE_THRESHOLD - 1 to true, subscriptionHealth(subId))
        assertEquals("PENDING" to null, rowState(dueNow), "a failure below the threshold must leave the queue alone")

        runBlocking { WebhookStore.recordSubscriptionFailure(subId, DEACTIVATE_THRESHOLD) }

        assertEquals(DEACTIVATE_THRESHOLD to false, subscriptionHealth(subId))
        for (id in listOf(dueNow, backingOff, staleClaim)) {
            assertEquals("FAILED" to WebhookStore.DEACTIVATED_ERROR, rowState(id), "row $id")
        }
        assertEquals("IN_FLIGHT" to null, rowState(liveClaim), "a live claim belongs to its poller")
        assertEquals("DELIVERED" to null, rowState(delivered))
        otherQueued.forEach { assertEquals("PENDING" to null, rowState(it), "another subscription's row $it") }

        // Revive it the way documentation/webhook-contract.md says to, then poll.
        setConsecutiveFailures(subId, 0)
        activateSubscription(subId)
        runBlocking { poller.pollOnce(System.currentTimeMillis()) }

        assertEquals(0, wm.wireMock.find(WireMock.postRequestedFor(WireMock.urlEqualTo("/hook"))).size, "an old event was replayed")
        assertEquals(1, wm.wireMock.find(WireMock.postRequestedFor(WireMock.urlEqualTo("/other"))).size)
        listOf(dueNow, backingOff, staleClaim).forEach { assertEquals("FAILED", rowState(it).first) }
    }

    @Test
    fun `a subscription switched off by hand keeps its queue`() {
        // Only the failure that switches it off retires the queue; an operator's own UPDATE does not.
        val worldId = createWorld("wh-retire-manual")
        val subId = insertSubscription(worldId, "http://127.0.0.1:9/hook", "x", """["*"]""")
        val queued = insertDelivery(subId)
        setConsecutiveFailures(subId, DEACTIVATE_THRESHOLD - 1)
        deactivateSubscription(subId)

        runBlocking { WebhookStore.recordSubscriptionFailure(subId, DEACTIVATE_THRESHOLD) }

        assertEquals("PENDING" to null, rowState(queued))
    }

    // --- MCO-357: claiming ---------------------------------------------------------------------

    @Test
    fun `two concurrent polls claim each row exactly once`(wm: WireMockRuntimeInfo) {
        // The duplicate-webhook scenario. Before claiming, both scans returned the same PENDING
        // rows and the row was only mutated after the POST returned, so every delivery would have
        // gone out twice the moment Fly ran a second machine.
        val worldId = createWorld("wh-concurrent")
        val subId = insertSubscription(worldId, wm.httpBaseUrl + "/hook", "x", """["*"]""")
        val ids = (1..20).map { insertDelivery(subId) }.toSet()

        val (first, second) = runBlocking {
            val a = async { WebhookStore.claimDueDeliveries(WebhookDeliveryPoller.MAX_ATTEMPTS).getOrThrow() }
            val b = async { WebhookStore.claimDueDeliveries(WebhookDeliveryPoller.MAX_ATTEMPTS).getOrThrow() }
            a.await() to b.await()
        }

        val firstIds = first.map { it.id }
        val secondIds = second.map { it.id }

        assertTrue(
            firstIds.intersect(secondIds.toSet()).isEmpty(),
            "the same row was claimed by both polls: ${firstIds.intersect(secondIds.toSet())}",
        )
        assertEquals(
            ids, (firstIds + secondIds).toSet(),
            "every row should be claimed exactly once between the two polls",
        )
    }

    @Test
    fun `a claimed row is invisible to the next poll`(wm: WireMockRuntimeInfo) {
        val worldId = createWorld("wh-claimed-hidden")
        val subId = insertSubscription(worldId, wm.httpBaseUrl + "/hook", "x", """["*"]""")
        insertDelivery(subId)

        val first = runBlocking { WebhookStore.claimDueDeliveries(WebhookDeliveryPoller.MAX_ATTEMPTS).getOrThrow() }
        val second = runBlocking { WebhookStore.claimDueDeliveries(WebhookDeliveryPoller.MAX_ATTEMPTS).getOrThrow() }

        assertEquals(1, first.size, "the first poll should claim the row")
        assertTrue(second.isEmpty(), "a claimed row must not be handed out again inside the lease")
    }

    @Test
    fun `a stranded claim is reclaimed once its lease expires`(wm: WireMockRuntimeInfo) {
        // A poller killed between claiming and delivering leaves the row IN_FLIGHT with nobody
        // coming back for it. Without reclaim that webhook is simply lost.
        val worldId = createWorld("wh-stranded")
        val subId = insertSubscription(worldId, wm.httpBaseUrl + "/hook", "x", """["*"]""")
        val deliveryId = insertDelivery(subId)

        runBlocking { WebhookStore.claimDueDeliveries(WebhookDeliveryPoller.MAX_ATTEMPTS).getOrThrow() }
        assertTrue(runBlocking { WebhookStore.claimDueDeliveries(WebhookDeliveryPoller.MAX_ATTEMPTS).getOrThrow() }.isEmpty())

        ageClaim(deliveryId, minutes = 10)

        val reclaimed = runBlocking { WebhookStore.claimDueDeliveries(WebhookDeliveryPoller.MAX_ATTEMPTS).getOrThrow() }
        assertEquals(listOf(deliveryId), reclaimed.map { it.id })
    }

    @Test
    fun `repeated stranding spends the retry budget instead of redelivering forever`(wm: WireMockRuntimeInfo) {
        // The reclaim path used to be free: it set status and claimed_at but never touched
        // attempts, and attempts is bumped only by failOrReschedule — which by definition does not
        // run when the poller dies. So a row that stranded repeatedly was redelivered every lease
        // period forever, MAX_ATTEMPTS never applying, and it was never eligible for pruning
        // either because pruneOldDeliveries only sweeps terminal rows.
        //
        // The realistic trigger is not a dying machine: markDelivered swallows its own failures,
        // so a database error after a *successful* POST strands the row too. That is a duplicate
        // Discord message every five minutes, indefinitely.
        val worldId = createWorld("wh-strand-budget")
        val subId = insertSubscription(worldId, wm.httpBaseUrl + "/hook", "x", """["*"]""")
        val deliveryId = insertDelivery(subId)

        // The first claim comes off the PENDING arm — it is the delivery's first outing, not a
        // strand, so it deliberately does not spend an attempt.
        assertEquals(
            listOf(deliveryId),
            runBlocking { WebhookStore.claimDueDeliveries(WebhookDeliveryPoller.MAX_ATTEMPTS).getOrThrow() }.map { it.id },
        )

        // Every reclaim after that does spend one.
        repeat(WebhookDeliveryPoller.MAX_ATTEMPTS) { strand ->
            ageClaim(deliveryId, minutes = 10)
            val reclaimed = runBlocking { WebhookStore.claimDueDeliveries(WebhookDeliveryPoller.MAX_ATTEMPTS).getOrThrow() }
            assertEquals(listOf(deliveryId), reclaimed.map { it.id }, "strand #$strand should still be reclaimable")
            assertEquals(strand + 1, deliveryStatus(subId).second, "strand #$strand should have spent an attempt")
        }

        ageClaim(deliveryId, minutes = 10)
        assertTrue(
            runBlocking { WebhookStore.claimDueDeliveries(WebhookDeliveryPoller.MAX_ATTEMPTS).getOrThrow() }.isEmpty(),
            "a row that has stranded MAX_ATTEMPTS times must stop being reclaimed",
        )

        // ...and must not be left IN_FLIGHT forever, which would leak the row and keep the poller
        // waking for a claim expiry that never resolves.
        runBlocking { WebhookStore.failAbandonedClaims(WebhookDeliveryPoller.MAX_ATTEMPTS) }
        assertEquals("FAILED", deliveryStatus(subId).first)
    }

    @Test
    fun `a poller whose lease lapsed cannot overwrite the outcome of the poller that superseded it`(
        wm: WireMockRuntimeInfo,
    ) {
        // The lease expiring lets someone else take the row, but on its own it does not fence the
        // original writer out. Poller A stalls past its lease; B reclaims, delivers and marks the
        // row DELIVERED; A's delayed failOrReschedule then lands and rewrites it back to PENDING
        // with an incremented attempt — and it is delivered a third time.
        //
        // Simulated by calling the store in that order, which is exactly what the two pollers do.
        val worldId = createWorld("wh-fencing")
        val subId = insertSubscription(worldId, wm.httpBaseUrl + "/hook", "x", """["*"]""")
        val deliveryId = insertDelivery(subId)

        runBlocking { WebhookStore.claimDueDeliveries(WebhookDeliveryPoller.MAX_ATTEMPTS).getOrThrow() }   // poller A claims
        ageClaim(deliveryId, minutes = 10)                                                    // A stalls past its lease
        runBlocking { WebhookStore.claimDueDeliveries(WebhookDeliveryPoller.MAX_ATTEMPTS).getOrThrow() }   // poller B reclaims
        runBlocking { WebhookStore.markDelivered(listOf(deliveryId)) }                        // B succeeds
        assertEquals("DELIVERED", deliveryStatus(subId).first)

        // A finally comes back and reports its failure.
        runBlocking { WebhookStore.failOrReschedule(listOf(deliveryId), WebhookDeliveryPoller.MAX_ATTEMPTS, "stale") }

        assertEquals(
            "DELIVERED", deliveryStatus(subId).first,
            "a superseded write must be a no-op, not a resurrection of a finished delivery",
        )
    }

    @Test
    fun `an expiring claim schedules a wake, so a stranded row is not left for the daily cleanup`(
        wm: WireMockRuntimeInfo,
    ) {
        val worldId = createWorld("wh-stranded-wake")
        val subId = insertSubscription(worldId, wm.httpBaseUrl + "/hook", "x", """["*"]""")
        insertDelivery(subId)

        runBlocking { WebhookStore.claimDueDeliveries(WebhookDeliveryPoller.MAX_ATTEMPTS).getOrThrow() }

        // No PENDING row remains, so the old query returned null here and the poller would have
        // slept until the once-a-day cleanup — a 24 hour delay on a webhook.
        val next = runBlocking { WebhookStore.findNextScheduledDeliveryAt().getOrThrow() }
        assertTrue(next != null, "an in-flight claim should still schedule a wake for its expiry")
    }

    @Test
    fun `a delivery carries its outbox row ids so a receiver can dedup our retries`(wm: WireMockRuntimeInfo) {
        val worldId = createWorld("wh-delivery-ids")
        val subId = insertSubscription(worldId, wm.httpBaseUrl + "/hook", "x", """["*"]""")
        val deliveryId = insertDelivery(subId)
        wm.wireMock.register(WireMock.post("/hook").willReturn(WireMock.aResponse().withStatus(200)))

        runBlocking { poller.pollOnce(System.currentTimeMillis()) }

        wm.wireMock.verifyThat(
            WireMock.postRequestedFor(WireMock.urlEqualTo("/hook"))
                .withHeader(WebhookDeliveryPoller.DELIVERY_IDS_HEADER, WireMock.equalTo("$deliveryId"))
        )
    }

    /** Backdates a claim so the lease looks expired, without sleeping through it. */
    private fun ageClaim(deliveryId: Long, minutes: Long) {
        Database.getConnection().use { conn ->
            conn.prepareStatement(
                "UPDATE webhook_deliveries SET claimed_at = CURRENT_TIMESTAMP - make_interval(mins => ?) WHERE id = ?"
            ).use { st ->
                st.setInt(1, minutes.toInt())
                st.setLong(2, deliveryId)
                st.executeUpdate()
            }
        }
    }

    @Test
    fun `findNextScheduledDeliveryAt is null when the outbox is empty`() = runBlocking {
        // Fresh world, no subscription, no deliveries at all.
        createWorld("wh-empty")
        assertEquals(null, WebhookStore.findNextScheduledDeliveryAt().getOrThrow())
    }

    @Test
    fun `findNextScheduledDeliveryAt is the earliest PENDING row across active subscriptions`(wm: WireMockRuntimeInfo) {
        val worldId = createWorld("wh-schedule")
        val laterSubId = insertSubscription(worldId, wm.httpBaseUrl + "/a", "x", """["*"]""")
        val soonerSubId = insertSubscription(worldId, wm.httpBaseUrl + "/b", "x", """["*"]""")
        setNextAttemptAt(insertDelivery(laterSubId), Instant.now().plusSeconds(300))
        val soonerAt = Instant.now().plusSeconds(30)
        setNextAttemptAt(insertDelivery(soonerSubId), soonerAt)

        val next = runBlocking { WebhookStore.findNextScheduledDeliveryAt().getOrThrow() }

        assertTrue(next != null && next.isBefore(soonerAt.plusSeconds(1)) && next.isAfter(soonerAt.minusSeconds(1)))
    }

    @Test
    fun `findNextScheduledDeliveryAt ignores rows whose subscription is inactive`(wm: WireMockRuntimeInfo) {
        val worldId = createWorld("wh-inactive-sched")
        val subId = insertSubscription(worldId, wm.httpBaseUrl + "/hook", "x", """["*"]""")
        setNextAttemptAt(insertDelivery(subId), Instant.now().plusSeconds(30))
        deactivateSubscription(subId)

        assertEquals(null, runBlocking { WebhookStore.findNextScheduledDeliveryAt().getOrThrow() })
    }

    @Test
    fun `after a failed delivery the schedule reflects the backoff, then quiesces once FAILED`(wm: WireMockRuntimeInfo) {
        val worldId = createWorld("wh-backoff")
        val subId = insertSubscription(worldId, wm.httpBaseUrl + "/hook", "x", """["*"]""")
        wm.wireMock.register(WireMock.post("/hook").willReturn(WireMock.aResponse().withStatus(500)))

        fanOutAndPoll(ProjectCreated(worldId, user.id, Instant.now(), 1, "A"))

        // One failure: rescheduled ~30s out (first-attempt backoff) -- this is the timestamp
        // `awaitNextWake` would wake the loop on, not a fixed 5s tick.
        assertEquals("PENDING" to 1, deliveryStatus(subId))
        val afterFirstFailure = runBlocking { WebhookStore.findNextScheduledDeliveryAt().getOrThrow() }
        val expectedAt = Instant.now().plusSeconds(30)
        assertTrue(
            afterFirstFailure != null &&
                afterFirstFailure.isAfter(expectedAt.minusSeconds(5)) &&
                afterFirstFailure.isBefore(expectedAt.plusSeconds(5)),
            "expected the next wake ~30s out, got $afterFirstFailure",
        )

        // Drive it to FAILED without waiting out the real backoff: two more failed attempts exhaust
        // WebhookDeliveryPoller.MAX_ATTEMPTS.
        //
        // Each attempt claims the row first. That is not ceremony — failOrReschedule is fenced on
        // status = 'IN_FLIGHT', so a poller can only report an outcome for a row it actually
        // holds. Reporting one without claiming is exactly the stale write the fence exists to
        // suppress, and this test used to do it.
        val ids = listOf(deliveryIdFor(subId))
        repeat(2) {
            setNextAttemptAt(ids.single(), Instant.now().minusSeconds(1))
            runBlocking {
                WebhookStore.claimDueDeliveries(WebhookDeliveryPoller.MAX_ATTEMPTS).getOrThrow()
                WebhookStore.failOrReschedule(ids, WebhookDeliveryPoller.MAX_ATTEMPTS, "boom")
            }
        }

        assertEquals("FAILED" to 3, deliveryStatus(subId))
        // Nothing left to schedule: the loop can now park indefinitely again.
        assertEquals(null, runBlocking { WebhookStore.findNextScheduledDeliveryAt().getOrThrow() })
    }

    // --- helpers -------------------------------------------------------------

    private fun fanOutAndPoll(event: ProjectCreated) = runBlocking {
        consumer.handle(event)
        poller.pollOnce(System.currentTimeMillis())
    }

    private fun createWorld(name: String): Int = runBlocking {
        val result = CreateWorldStep(user).process(
            CreateWorldInput(name, "test", MinecraftVersion.fromString("1.21.4"))
        )
        (result as Result.Success).value
    }

    private fun insertSubscription(worldId: Int, url: String, secret: String, filterJson: String): Int = runBlocking {
        val result = DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                """
                INSERT INTO webhook_subscriptions (world_id, callback_url, secret, event_filter)
                VALUES (?, ?, ?, ?::jsonb)
                RETURNING id
                """.trimIndent()
            ),
            parameterSetter = { statement, _ ->
                statement.setInt(1, worldId)
                statement.setString(2, url)
                statement.setString(3, secret)
                statement.setString(4, filterJson)
            },
        ).process(Unit)
        (result as Result.Success).value
    }

    /** (status, attempts) of the single delivery row for [subId]. */
    private fun deliveryStatus(subId: Int): Pair<String, Int> =
        Database.getConnection().use { conn ->
            conn.prepareStatement("SELECT status, attempts FROM webhook_deliveries WHERE subscription_id = ?").use { st ->
                st.setInt(1, subId)
                st.executeQuery().use { rs ->
                    assertTrue(rs.next(), "expected a delivery row for subscription $subId")
                    rs.getString("status") to rs.getInt("attempts")
                }
            }
        }

    /** (consecutive_failures, active) for [subId]. */
    private fun subscriptionHealth(subId: Int): Pair<Int, Boolean> =
        Database.getConnection().use { conn ->
            conn.prepareStatement("SELECT consecutive_failures, active FROM webhook_subscriptions WHERE id = ?").use { st ->
                st.setInt(1, subId)
                st.executeQuery().use { rs ->
                    assertTrue(rs.next(), "expected subscription $subId")
                    rs.getInt("consecutive_failures") to rs.getBoolean("active")
                }
            }
        }

    /** Inserts one PENDING outbox row (due immediately) for [subId] and returns its id. */
    private fun insertDelivery(subId: Int): Long =
        Database.getConnection().use { conn ->
            conn.prepareStatement(
                """
                INSERT INTO webhook_deliveries (subscription_id, event_type, payload)
                VALUES (?, 'project_created', '{}'::jsonb)
                RETURNING id
                """.trimIndent()
            ).use { st ->
                st.setInt(1, subId)
                st.executeQuery().use { rs ->
                    assertTrue(rs.next())
                    rs.getLong("id")
                }
            }
        }

    /** The single delivery row id for [subId] (test setups in this file insert at most one). */
    private fun deliveryIdFor(subId: Int): Long =
        Database.getConnection().use { conn ->
            conn.prepareStatement("SELECT id FROM webhook_deliveries WHERE subscription_id = ?").use { st ->
                st.setInt(1, subId)
                st.executeQuery().use { rs ->
                    assertTrue(rs.next(), "expected a delivery row for subscription $subId")
                    rs.getLong("id")
                }
            }
        }

    private fun setNextAttemptAt(deliveryId: Long, at: Instant) {
        Database.getConnection().use { conn ->
            conn.prepareStatement("UPDATE webhook_deliveries SET next_attempt_at = ? WHERE id = ?").use { st ->
                st.setTimestamp(1, java.sql.Timestamp.from(at))
                st.setLong(2, deliveryId)
                st.executeUpdate()
            }
        }
    }

    /** Formatted messages [WebhookStore] logged while [block] ran. */
    private fun capturingStoreLog(block: () -> Unit): List<String> {
        val logger = LoggerFactory.getLogger(WebhookStore::class.java) as Logger
        val appender = ListAppender<ILoggingEvent>().also { it.start() }
        logger.addAppender(appender)
        try {
            block()
        } finally {
            logger.detachAppender(appender)
        }
        return appender.list.map { it.formattedMessage }
    }

    private fun setConsecutiveFailures(subId: Int, failures: Int) {
        Database.getConnection().use { conn ->
            conn.prepareStatement("UPDATE webhook_subscriptions SET consecutive_failures = ? WHERE id = ?").use { st ->
                st.setInt(1, failures)
                st.setInt(2, subId)
                st.executeUpdate()
            }
        }
    }

    /** (status, last_error) of outbox row [deliveryId]. */
    private fun rowState(deliveryId: Long): Pair<String, String?> =
        Database.getConnection().use { conn ->
            conn.prepareStatement("SELECT status, last_error FROM webhook_deliveries WHERE id = ?").use { st ->
                st.setLong(1, deliveryId)
                st.executeQuery().use { rs ->
                    assertTrue(rs.next(), "expected delivery row $deliveryId")
                    rs.getString("status") to rs.getString("last_error")
                }
            }
        }

    private fun markInFlight(deliveryId: Long) {
        Database.getConnection().use { conn ->
            conn.prepareStatement(
                "UPDATE webhook_deliveries SET status = 'IN_FLIGHT', claimed_at = CURRENT_TIMESTAMP WHERE id = ?"
            ).use { st ->
                st.setLong(1, deliveryId)
                st.executeUpdate()
            }
        }
    }

    private fun setStatus(deliveryId: Long, status: String) {
        Database.getConnection().use { conn ->
            conn.prepareStatement(
                "UPDATE webhook_deliveries SET status = ?, delivered_at = CURRENT_TIMESTAMP WHERE id = ?"
            ).use { st ->
                st.setString(1, status)
                st.setLong(2, deliveryId)
                st.executeUpdate()
            }
        }
    }

    private fun activateSubscription(subId: Int) {
        Database.getConnection().use { conn ->
            conn.prepareStatement("UPDATE webhook_subscriptions SET active = true WHERE id = ?").use { st ->
                st.setInt(1, subId)
                st.executeUpdate()
            }
        }
    }

    private fun deactivateSubscription(subId: Int) {
        Database.getConnection().use { conn ->
            conn.prepareStatement("UPDATE webhook_subscriptions SET active = false WHERE id = ?").use { st ->
                st.setInt(1, subId)
                st.executeUpdate()
            }
        }
    }

    private companion object {
        const val DEACTIVATE_THRESHOLD = WebhookDeliveryPoller.DEACTIVATE_THRESHOLD
        const val DEACTIVATED_PREFIX = "Webhook subscription "
    }
}
