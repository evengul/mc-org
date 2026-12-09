package app.mcorg.presentation.plugins

import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.plugins.callid.*
import io.ktor.server.plugins.calllogging.*
import io.ktor.server.request.*
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingRoot
import io.ktor.util.AttributeKey
import org.slf4j.event.*
import java.util.UUID

/**
 * Upper bound on an accepted `X-Request-Id`. Long enough for a UUID or a typical upstream trace id,
 * short enough that nobody can push a paragraph into an indexed log field.
 */
const val MAX_CALL_ID_LENGTH = 64

/**
 * Characters an inbound call id may contain: what UUIDs, ULIDs and common trace ids use, and
 * nothing that could break a log line or a query. Notably excludes whitespace, quotes and control
 * characters.
 */
private val CALL_ID_PATTERN = Regex("^[A-Za-z0-9+/=_-]+$")

/**
 * True when an inbound `X-Request-Id` is safe to adopt as this call's id (MCO-341).
 *
 * The id lands in MDC and is rendered on every log line for the call, so it is caller-controlled
 * text in a field that will be indexed and queried once logs ship. The previous check was
 * `callId.isNotEmpty()`, which accepted newlines (log forging — a caller could inject what looks
 * like a second log line), megabyte strings (cost and cardinality), and anything else at all.
 *
 * Rejected ids are not an error: [CallId] falls through to the `generate` block below, so the call
 * still gets an id, just not the caller's.
 */
internal fun isAcceptableCallId(callId: String): Boolean =
    callId.isNotEmpty() && callId.length <= MAX_CALL_ID_LENGTH && CALL_ID_PATTERN.matches(callId)

/**
 * MDC keys allowed to reach the log encoder.
 *
 * Today's pattern renders only `%X{call-id}`, so anything else put in MDC is silently dropped —
 * `GetServerFilesPipeline` already puts `minecraftVersion` there and it never appears. That
 * changes the moment a JSON encoder is configured for Axiom (MCO-343): a JSON encoder emits the
 * *entire* MDC map. Establishing the allowlist now means that switch cannot quietly start
 * publishing whatever some pipeline happened to stash.
 *
 * Adding a key here is a decision to publish it — check it against documentation/logging.md first.
 */
val ALLOWED_MDC_KEYS: Set<String> = setOf("call-id")

/** The matched route's template, stashed when routing picks it so the log line can name it. */
private val ROUTE_TEMPLATE = AttributeKey<String>("SeamRouteTemplate")

/**
 * A route as its template, `/worlds/{worldId}/projects/{projectId}`, so one line per endpoint
 * aggregates across ids. Ktor renders selectors that match no path text as path segments in
 * parentheses — `(method:GET)`, `(header:HX-Request=true)` — and those are dropped.
 */
internal fun routeTemplate(route: Route): String =
    route.toString().replace(SELECTOR_SEGMENT, "").ifEmpty { "/" }

/** A `/(…)` selector segment, whole, so one whose text holds a slash (`text/html`) goes too. */
private val SELECTOR_SEGMENT = Regex("/\\([^)]*\\)")

/**
 * True for a speculative fetch: `Sec-Purpose: prefetch` (or `prefetch;prerender`), and the
 * legacy `Purpose: prefetch`, in any of the header's values. The access log's `prefetch=1` and the
 * GETs that skip their side effects on a prefetch (`ApplicationCall.isPrefetch`) read this one
 * function, so the two cannot disagree. Only the verdict is logged, never the header's text (logging.md
 * rule 9: caller input does not land in a log field).
 */
internal fun isPrefetch(request: ApplicationRequest): Boolean =
    listOf("Sec-Purpose", "Purpose").any { name ->
        request.headers.getAll(name)?.any { it.contains("prefetch", ignoreCase = true) } == true
    }

/**
 * The one line every inbound request leaves (MCO-637), in `key=value` form so APL's `parse-kv`
 * splits it in Axiom without a JSON encoder:
 *
 * `inbound method=GET path=/worlds/7 route=/worlds/{worldId} status=200 ms=41 call=<id> auth=valid sql=3 db_ms=12 plans=0 derive_ms=0`
 *
 * `path()`, never `uri`: the query string stays out (logging.md rule 2). No header, no body and no
 * response header either — Ktor's default format appends `-> <Location>` to a redirect, which put
 * the sign-in redirect's `state` query parameter in every sign-in's log line.
 */
internal fun inboundLogLine(call: ApplicationCall): String = buildString {
    append("inbound method=").append(call.request.httpMethod.value)
    append(" path=").append(call.request.path())
    append(" route=").append(call.attributes.getOrNull(ROUTE_TEMPLATE) ?: "-")
    append(" status=").append(call.response.status()?.value ?: "-")
    append(" ms=").append(call.processingTimeMillis())
    append(" call=").append(call.callId ?: "-")
    // Why AuthPlugin let the call through or sent it to sign-in (MCO-828). `-` when it did not
    // judge the call: an exempt path, or one no route matched.
    append(" auth=").append(call.attributes.getOrNull(AUTH_VERDICT)?.logValue ?: "-")
    // What the request cost (MCO-635). Counts and durations only, so nothing here can carry user
    // data. `derive_ms` is engine time alone; the derivation's own reads are in `db_ms`.
    call.attributes.getOrNull(REQUEST_COST)?.let { cost ->
        append(" sql=").append(cost.statements)
        append(" db_ms=").append(cost.dbNanos / 1_000_000)
        append(" plans=").append(cost.derivations)
        append(" derive_ms=").append(cost.deriveNanos / 1_000_000)
    }
    if (isPrefetch(call.request)) append(" prefetch=1")
}

fun Application.configureMonitoring() {
    configureRequestCost()
    install(CallLogging) {
        level = Level.INFO
        filter { call -> call.request.path().startsWith("/") }
        callIdMdc("call-id")
        format { call -> inboundLogLine(call) }
    }
    monitor.subscribe(RoutingRoot.RoutingCallStarted) { call ->
        call.attributes.put(ROUTE_TEMPLATE, routeTemplate(call.route))
    }
    install(CallId) {
        header(HttpHeaders.XRequestId)
        verify { callId: String -> isAcceptableCallId(callId) }
        // Every call gets an id even when the caller supplied none, or supplied one we rejected.
        // MCO-350 wants this same id surfaced to the user on an error page so they can quote it —
        // keep it generated in one place.
        generate { UUID.randomUUID().toString() }
    }
}
