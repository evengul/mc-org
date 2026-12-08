package app.mcorg.pipeline.auth

import app.mcorg.presentation.templated.landing.signingInPage
import app.mcorg.presentation.utils.respondHtml
import io.ktor.http.HttpHeaders
import io.ktor.http.Parameters
import io.ktor.http.formUrlEncode
import io.ktor.server.application.*
import io.ktor.server.response.*

/**
 * The parameters [handleSignIn] reads, and the only ones carried forward. Microsoft also sends
 * `session_state` and `error_description`; the chain ignores both, and the description is whatever
 * the caller typed (MCO-438).
 */
private val FORWARDED_PARAMETERS = listOf("code", "state", "error")

/**
 * Microsoft's redirect URI: answers at once with "Signing you in…" and forwards to the chain at
 * [MICROSOFT_COMPLETE_PATH] (MCO-772). The chain spends seconds on Microsoft, Xbox, XSTS and
 * Minecraft before it answers, and until this page existed the browser showed a blank tab for all
 * of it.
 *
 * Nothing here is state: `code` and `state` stay in the URL and the nonce stays in its cookie, which
 * this page neither reads nor clears. The forward is the same browser asking for the same thing at
 * another path, so the chain's checks are exactly the ones it always ran.
 *
 * No database, no upstream call and no log line beyond the inbound one, which carries the path and
 * never the query (documentation/logging.md). That is also why it sits outside the sign-in rate
 * limit: it costs a page render, like `/sign-in`, and the path that spends the code is limited.
 *
 * The page carries the code, so it is `no-store` and sends no Referer (`Referrer-Policy` is set by
 * path in HTTP.kt, since the security headers are appended before any route runs).
 *
 * A callback without a code has nothing to wait for (the player declined, or the URL is not from
 * Microsoft), so it is redirected straight to the chain, which shows the same page it always has.
 */
suspend fun ApplicationCall.handleSignInPassThrough() {
    val forward = Parameters.build {
        FORWARDED_PARAMETERS.forEach { name -> parameters[name]?.let { append(name, it) } }
    }
    val target = if (forward.isEmpty()) MICROSOFT_COMPLETE_PATH else "$MICROSOFT_COMPLETE_PATH?${forward.formUrlEncode()}"

    if (forward["code"] == null) {
        respondRedirect(target)
        return
    }

    response.headers.append(HttpHeaders.CacheControl, "no-store")
    respondHtml(signingInPage(target))
}
