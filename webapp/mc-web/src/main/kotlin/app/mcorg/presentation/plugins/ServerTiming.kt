package app.mcorg.presentation.plugins

import app.mcorg.pipeline.RequestCost
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.server.application.*
import io.ktor.util.AttributeKey
import kotlinx.coroutines.withContext
import java.util.Locale

/** The call's [RequestCost], for readers outside its coroutine: the log line and the header. */
internal val REQUEST_COST = AttributeKey<RequestCost>("SeamRequestCost")

/**
 * Gives every call a [RequestCost] in its coroutine context, so the database layer and the planner
 * can record into it (MCO-635). Setup runs before routing and every route plugin, so a plugin's
 * own statements (a role lookup on a cache miss) are charged to the request too.
 */
fun Application.configureRequestCost() {
    intercept(ApplicationCallPipeline.Setup) {
        val cost = RequestCost()
        call.attributes.put(REQUEST_COST, cost)
        withContext(cost) { proceed() }
    }
}

private fun ms(nanos: Long): String = String.format(Locale.ROOT, "%.1f", nanos / 1_000_000.0)

/**
 * The `Server-Timing` value for [cost], as of [now]:
 *
 * `db;dur=412.3;desc="17 statements", derive;dur=120.0;desc="1 derivation", render;dur=8.1, total;dur=545.2`
 *
 * `render` is the tail after the last database or engine work ([RequestCost.renderNanos]).
 * `total` is the time until the response starts, so the HTML's transfer is not in it. The counts
 * are in `desc` because the header has no other place for a number that is not a duration.
 */
internal fun serverTimingValue(cost: RequestCost, now: Long = System.nanoTime()): String = buildList {
    val statements = cost.statements
    add("db;dur=${ms(cost.dbNanos)};desc=\"$statements statement${if (statements == 1) "" else "s"}\"")
    val derivations = cost.derivations
    add("derive;dur=${ms(cost.deriveNanos)};desc=\"$derivations derivation${if (derivations == 1) "" else "s"}\"")
    add("render;dur=${ms(cost.renderNanos(now))}")
    add("total;dur=${ms(now - cost.startNanos)}")
}.joinToString(", ")

/**
 * Sends `Server-Timing` on the routes it is installed on (MCO-635): the main pages and the htmx
 * mutations the speed work measures. DevTools shows it under Network → Timing, and a `curl -D -`
 * prints it.
 *
 * Opt-in per route rather than app-wide: the figures describe server internals, and the signed-out
 * routes (sign-in above all) have no reader for them. Every route installing it is behind sign-in,
 * and all but `/worlds` behind world membership. A parent plugin's refusal (a 401 or 403, or the
 * sign-in redirect) still passes through this hook, so those responses are skipped: the header goes
 * only to a caller the route served. The same counts reach the log line for every route regardless
 * (`inboundLogLine`).
 */
val ServerTiming = createRouteScopedPlugin("ServerTiming") {
    onCallRespond { call, body ->
        val cost = call.attributes.getOrNull(REQUEST_COST) ?: return@onCallRespond
        if (!sendsServerTiming(statusOf(call, body))) return@onCallRespond
        call.response.headers.append("Server-Timing", serverTimingValue(cost))
    }
}

/**
 * The status this response will go out with. `respondRedirect` and `respond(HttpStatusCode)` pass
 * the status as the message and only set it on the response later in the send pipeline, so the
 * response's own status is still empty when this hook runs.
 */
private fun statusOf(call: ApplicationCall, body: Any): HttpStatusCode? =
    body as? HttpStatusCode ?: (body as? OutgoingContent)?.status ?: call.response.status()

/** False for refusals and redirects, which a parent plugin may have sent before the route ran. */
internal fun sendsServerTiming(status: HttpStatusCode?): Boolean =
    status == null || (status.value !in 300..399 && status != HttpStatusCode.Unauthorized && status != HttpStatusCode.Forbidden)
