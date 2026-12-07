package app.mcorg.presentation.security

import app.mcorg.config.AppConfig
import io.ktor.http.Url
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.header
import io.ktor.server.request.host

/**
 * CSRF gate for a state-changing POST from a plain form (there is no CSRF-token infra). When an
 * `Origin` (or, as a fallback, `Referer`) header is present, its host must match the request host
 * or the configured APP_HOST; otherwise the request is treated as cross-origin. A malformed header
 * is treated as cross-origin (fail closed). When neither header is present, allow (don't break
 * legit same-origin).
 *
 * Used by `/link` (MCO-236) and by `/files/report` (MCO-780). The report takes no cookie, so a
 * forged one would not act as anyone; the gate stops another site from making its visitors'
 * browsers report files from thousands of addresses, past the per-address limit.
 */
fun ApplicationCall.isCrossOriginPost(): Boolean {
    val header = request.header("Origin") ?: request.header("Referer") ?: return false
    val originHost = runCatching { Url(header).host }.getOrNull()?.takeIf { it.isNotBlank() } ?: return true
    val allowed = buildSet {
        add(request.host())
        AppConfig.appHost?.takeIf { it.isNotBlank() }?.let { add(it) }
    }
    return originHost !in allowed
}
