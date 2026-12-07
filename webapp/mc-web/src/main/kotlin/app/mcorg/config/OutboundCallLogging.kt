package app.mcorg.config

import io.ktor.client.plugins.api.Send
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.http.contentLength
import io.ktor.http.encodedPath
import io.ktor.util.AttributeKey
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory
import org.slf4j.MDC

/**
 * The attempt number under [io.ktor.client.plugins.HttpRequestRetry]. Set by the retry's
 * `modifyRequest` (see [apiClientConfig]); absent means the first attempt. The retry builds each
 * attempt's request afresh, so a counter kept by this plugin would read 1 every time.
 */
val OUTBOUND_ATTEMPT = AttributeKey<Int>("SeamOutboundAttempt")

/**
 * The `webhook_deliveries` ids a webhook POST carries. A webhook line logs these instead of the
 * callback's path: callback URLs are supplied by whoever registers the webhook, and Discord-style
 * URLs carry their capability token in the path (`/api/webhooks/{id}/{token}`).
 */
val OUTBOUND_DELIVERY_IDS = AttributeKey<List<Long>>("SeamOutboundDeliveryIds")

internal const val API_CLIENT = "api"
internal const val WEBHOOK_CLIENT = "webhook"
internal const val TEXTURES_CLIENT = "textures"

class OutboundCallLoggingConfig {
    /** `api`, `webhook` or `textures`: which [OutboundHttp] client the line came from. */
    var client: String = "-"
}

private val logger = LoggerFactory.getLogger("app.mcorg.http.outbound")

/**
 * One line per outbound attempt (MCO-637), so the five sequential sign-in calls show where the
 * time went, and a call that only succeeded on its third try is no longer invisible:
 *
 * `outbound client=api method=POST host=user.auth.xboxlive.com path=/user/authenticate status=200 ms=412 attempt=1 call=<id> bytes=1234`
 *
 * A failed attempt has `error=<exception class>` in place of `status`, and no `bytes`.
 *
 * Ours rather than Ktor's `Logging` plugin, which logs full URLs with query strings at every
 * useful level, `Authorization` at HEADERS, and no duration.
 *
 * What it reads, and nothing else (documentation/logging.md): method, host, the path without its
 * query, the status, `Content-Length`, and an exception's class — never its message (rule 1), a
 * header, or a body. The body is never touched: the server.jar download streams through [OutboundHttp.api],
 * so `ms` is time to response headers, not to the last byte, and `bytes` is `-` when the response
 * has no `Content-Length`.
 *
 * `call` is the inbound request's call id, read from MDC; it survives the request's hops through
 * `Dispatchers.IO` and the client. Calls no request caused — webhook delivery, the nightly ingest —
 * log `call=-`.
 */
val OutboundCallLogging = createClientPlugin("SeamOutboundCallLogging", ::OutboundCallLoggingConfig) {
    val client = pluginConfig.client

    on(Send) { request ->
        val prefix = outboundLinePrefix(client, request)
        val suffix = " attempt=${request.attributes.getOrNull(OUTBOUND_ATTEMPT) ?: 1} call=${MDC.get("call-id") ?: "-"}"
        val started = System.nanoTime()
        fun elapsed() = (System.nanoTime() - started) / 1_000_000
        try {
            val call = proceed(request)
            val bytes = call.response.contentLength()?.toString() ?: "-"
            logger.info("$prefix status=${call.response.status.value} ms=${elapsed()}$suffix bytes=$bytes")
            call
        } catch (e: CancellationException) {
            // HttpTimeout sits outside this hook and ends a slow attempt by cancelling it, so the
            // slowest calls arrive here, not below: name what caused the cancellation. Still rethrown
            // as is: shutdown and a cancelled caller are not upstream failures (OutboundHttp's
            // lifecycle note), and HttpTimeout turns it into HttpRequestTimeoutException further out.
            logger.info("$prefix error=${cancellationCause(e)} ms=${elapsed()}$suffix")
            throw e
        } catch (e: Throwable) {
            logger.info("$prefix error=${e::class.java.simpleName} ms=${elapsed()}$suffix")
            throw e
        }
    }
}

/** The class of the first cause that is not itself a cancellation, else `Cancelled`. Class only (rule 1). */
private fun cancellationCause(e: CancellationException): String =
    generateSequence<Throwable>(e) { it.cause }
        .take(8)
        .firstOrNull { it !is CancellationException }
        ?.let { it::class.java.simpleName }
        ?: "Cancelled"

internal fun outboundLinePrefix(client: String, request: HttpRequestBuilder): String = buildString {
    append("outbound client=").append(client)
    append(" method=").append(request.method.value)
    append(" host=").append(request.url.host)
    if (client == WEBHOOK_CLIENT) {
        // Never the path, even when a caller forgot the ids: see OUTBOUND_DELIVERY_IDS.
        val deliveries = request.attributes.getOrNull(OUTBOUND_DELIVERY_IDS).orEmpty()
        append(" delivery=").append(deliveries.firstOrNull() ?: "-")
        append(" batch=").append(deliveries.size)
    } else {
        append(" path=").append(request.url.encodedPath.ifEmpty { "/" })
    }
}
