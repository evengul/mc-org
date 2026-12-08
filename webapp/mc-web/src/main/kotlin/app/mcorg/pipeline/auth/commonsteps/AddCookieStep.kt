package app.mcorg.pipeline.auth.commonsteps

import app.mcorg.config.AppConfig
import app.mcorg.domain.Local
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.Step
import app.mcorg.presentation.consts.AUTH_COOKIE
import app.mcorg.presentation.security.SessionPolicy
import io.ktor.server.response.*
import io.ktor.util.date.*
import java.time.Instant

/**
 * Sets the session cookie. It expires with the token it carries: pass [expiresAt] from
 * [MintedSession] when there is one. The default matches a token minted now for a fresh sign-in.
 */
data class AddCookieStep(
    val cookies: ResponseCookies,
    val host: String,
    val expiresAt: Instant? = null,
) : Step<String, Nothing, Unit> {
    override suspend fun process(input: String): Result<Nothing, Unit> {
        val expires = GMTDate(timestamp = (expiresAt ?: Instant.now().plus(SessionPolicy.IDLE_TIMEOUT)).toEpochMilli())
        // SameSite=Lax blunts CSRF on state-changing POSTs (e.g. /link) while keeping top-level
        // navigations authenticated.
        //
        // Secure everywhere except Local (MCO-356). It used to be Production-only, which left the
        // TEST preview — internet-reachable, and fronting a copy-on-write fork of production data
        // — serving its session cookie without Secure. Local stays exempt so http://localhost
        // development still works.
        val secure = AppConfig.env != Local
        val sameSite = mapOf("SameSite" to "Lax")
        if (host == "false") {
            cookies.append(AUTH_COOKIE, input, httpOnly = true, expires = expires, path = "/", secure = secure, extensions = sameSite)
        } else {
            cookies.append(AUTH_COOKIE, input, httpOnly = true, expires = expires, path = "/", domain = host, secure = secure, extensions = sameSite)
        }
        return Result.success(Unit)
    }
}
