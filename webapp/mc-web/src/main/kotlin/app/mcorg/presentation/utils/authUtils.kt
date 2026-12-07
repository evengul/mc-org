package app.mcorg.presentation.utils

import app.mcorg.config.AppConfig
import app.mcorg.domain.Local
import app.mcorg.domain.model.user.TokenProfile
import app.mcorg.pipeline.auth.commonsteps.ConvertTokenStep
import app.mcorg.pipeline.auth.commonsteps.GetTokenStep
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.pipeline.pipelineResult
import app.mcorg.presentation.consts.AUTH_COOKIE
import app.mcorg.presentation.consts.ISSUER
import io.ktor.http.HttpHeaders
import io.ktor.server.request.*
import kotlinx.coroutines.CancellationException
import io.ktor.server.application.*
import io.ktor.server.response.*
import io.ktor.util.*
import io.ktor.util.date.*
import java.net.URLEncoder

/**
 * The sign-in page, returning to [returnTo] afterwards. Encoded because [returnTo] carries a query
 * string, and for an HTMX request a path from a client header that may hold a literal `&`, either of
 * which would otherwise split into parameters of their own. The sign-in page still passes the
 * decoded value through `safeRedirectPath` before redirecting to it.
 */
fun signInRedirectUrl(returnTo: String) = "/auth/sign-in?redirect_to=${URLEncoder.encode(returnTo, Charsets.UTF_8)}"

fun ApplicationCall.storeUser(user: TokenProfile) = attributes.put(AttributeKey("user"), user)
fun ApplicationCall.getUser() = attributes[AttributeKey<TokenProfile>("user")]

/**
 * The player AuthPlugin stored, or null on a route someone may read signed out (MCO-691). For a
 * plugin; a handler drawing a page uses [currentUserOrNull], which also keeps it out of a shared
 * cache.
 */
fun ApplicationCall.getUserOrNull(): TokenProfile? = attributes.getOrNull(AttributeKey<TokenProfile>("user"))

/**
 * The signed-in player, for a page that shows a header either way (the status pages, /privacy,
 * MCO-719). Reads the user the auth plugin already resolved, else decodes the cookie's token
 * here. It only reads: a missing or bad token is a signed-out header, never a redirect and never a
 * cookie removal, so a 404 cannot turn into a sign-out loop. A page drawn for a signed-in player
 * is answered `Cache-Control: private`.
 */
suspend fun ApplicationCall.currentUserOrNull(): TokenProfile? {
    val user = resolveUser()
    // A page drawn for a person must not sit in a shared cache for the next visitor.
    if (user != null) response.headers.append(HttpHeaders.CacheControl, "private")
    return user
}

private suspend fun ApplicationCall.resolveUser(): TokenProfile? {
    attributes.getOrNull(AttributeKey<TokenProfile>("user"))?.let { return it }
    var user: TokenProfile? = null
    try {
        pipelineResult<AppFailure, Unit> {
            val token = GetTokenStep(AUTH_COOKIE).run(request.cookies)
            user = ConvertTokenStep(ISSUER).run(token)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        return null
    }
    return user
}

fun ResponseCookies.removeToken(host: String) {
    // Match the attributes set on the live cookie so the deletion cookie is accepted and the
    // session is reliably cleared — including Secure, which AddCookieStep now sets everywhere
    // except Local (MCO-356). Keep these two in step: a deletion whose attributes do not match
    // is silently ignored, and the symptom is "sign-out does nothing".
    val secure = AppConfig.env != Local
    val sameSite = mapOf("SameSite" to "Lax")
    if (host == "false") {
        append(AUTH_COOKIE, "", expires = GMTDate(-1), maxAge = 0, httpOnly = true, path = "/", secure = secure, extensions = sameSite)
    } else {
        append(AUTH_COOKIE, "", expires = GMTDate(-1), maxAge = 0, httpOnly = true, domain = host, path = "/", secure = secure, extensions = sameSite)
    }
}

