package app.mcorg.presentation.plugins

import app.mcorg.pipeline.Result
import app.mcorg.pipeline.pipelineResult
import app.mcorg.pipeline.auth.commonsteps.VerifiedSession
import app.mcorg.pipeline.auth.commonsteps.VerifySessionStep
import app.mcorg.pipeline.auth.commonsteps.GetTokenStep
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.pipeline.failure.SignOutReason
import app.mcorg.presentation.consts.AUTH_COOKIE
import app.mcorg.presentation.consts.ISSUER
import app.mcorg.presentation.security.refreshSessionIfDue
import app.mcorg.presentation.security.storeVerifiedSession
import app.mcorg.presentation.utils.getHost
import app.mcorg.presentation.utils.pageUri
import app.mcorg.presentation.utils.redirectClientOrBrowser
import app.mcorg.presentation.utils.removeToken
import app.mcorg.presentation.utils.signInRedirectUrl
import io.ktor.http.HttpMethod
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.createRouteScopedPlugin
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingHandler
import io.ktor.server.routing.RoutingNode
import io.ktor.server.routing.RoutingPipelineCall
import io.ktor.server.routing.method
import io.ktor.util.AttributeKey

/**
 * Path prefixes exempt from the JWT sign-in redirect. Static assets are served before auth, and
 * `/integrations/` is the machine-facing surface that carries its own shared-secret gate (e.g.
 * MachineEndpointAuthPlugin) and must not be bounced to the user sign-in flow.
 */
private val AUTH_EXEMPT_PREFIXES = listOf(
    "/static/",
    "/assets/",
    "/favicon.ico",
    "/integrations/",
    "/api/v1",
)

/**
 * Health endpoints, exempt by **exact** match rather than prefix (MCO-349).
 *
 * A platform health check arrives with no cookie, so without this it is redirected to sign-in and
 * Fly reads the 302 as unhealthy — every machine would be marked down by the very check meant to
 * confirm it is up. Neither endpoint discloses anything: `/test/ping` is a constant, `/test/ready`
 * is READY or NOT READY.
 *
 * Exact match, not a `/test/` prefix, so a future route under `/test` is authenticated by default
 * rather than exempt by accident.
 *
 * `fly.toml` and `dev.fly.toml` name the path Fly polls. `PingIT` reads both and fails if a path
 * either of them checks does not answer 200 with no credentials through EdgeOriginGate,
 * PreviewGate and this plugin (MCO-432).
 */
private val AUTH_EXEMPT_PATHS = setOf(
    "/test/ping",
    "/test/ready",
    // Read before anyone signs in, which is the point of it (MCO-662).
    "/privacy",
    // Reporting a stored file (MCO-780). A shared design is readable signed out (MCO-691), so its
    // files must be reportable signed out, and the report is a POST, which `readableSignedOut`
    // cannot mark. Exact path, the file id in the query or form: the handler reads the player
    // with `currentUserOrNull()`, and the route is rate limited and same-origin gated.
    "/files/report",
)

/** Set only by [readableSignedOut], on the GET node it creates. */
private val ReadableSignedOut = AttributeKey<Unit>("ReadableSignedOut")

/**
 * A GET that someone who is not signed in may read (MCO-691): the design catalog and a shared
 * design. Optional sign-in, not an exemption: [AuthPlugin] still reads the cookie and stores the
 * player when there is one, so a signed-in reader keeps their own private designs and owner
 * controls, and it only skips the redirect when there is none. The handler reads the player with
 * `currentUserOrNull()`, and every check below it must read "no player" as "shared only".
 *
 * A marker on the route rather than a second AuthPlugin installed here, because of when each runs.
 * A plugin installed on a leaf replaces the root's for that leaf, but runs after the plugins of
 * the routes between, so `IdeaVisibilityPlugin` on `/designs/{ideaId}` would look for a player
 * nobody had stored yet. The root plugin runs first and can see the route the request resolved to.
 *
 * Only a GET can be marked, and AuthPlugin also checks the request's method. The marker is on
 * this one node and is not inherited, so a route nested under it keeps the redirect.
 * `ReadableSignedOutRoutesTest` pins the set of marked routes.
 */
fun Route.readableSignedOut(body: RoutingHandler): Route = method(HttpMethod.Get) {
    (this as RoutingNode).attributes.put(ReadableSignedOut, Unit)
    handle(body)
}

/** The full paths of every route [readableSignedOut] marked under [root]. */
fun readableSignedOutRoutes(root: RoutingNode): Set<String> = buildSet {
    fun walk(node: RoutingNode) {
        if (node.attributes.contains(ReadableSignedOut)) add(node.toString())
        node.children.forEach(::walk)
    }
    walk(root)
}

private fun ApplicationCall.isReadableSignedOut(): Boolean =
    request.httpMethod == HttpMethod.Get &&
        (this as? RoutingPipelineCall)?.route?.attributes?.contains(ReadableSignedOut) == true

/**
 * What [AuthPlugin] made of the session cookie, for the `inbound` log line's `auth=` (MCO-828).
 * A verdict, never the cookie or anything read from it (logging.md rule 9).
 *
 * It judges the token alone. The ban and role checks after it answer with their own status (403,
 * the banned page), not with a sign-in redirect, so they are read from `status=`. Only `none` is
 * sent to `/auth/sign-in`; `expired` and `refused` clear the cookie and go to `/auth/sign-out`.
 */
internal enum class AuthVerdict(val logValue: String) {
    /** No session cookie on the request. */
    NONE("none"),
    VALID("valid"),
    /** A token of ours whose `exp` has passed. */
    EXPIRED("expired"),
    /** A cookie that is there but does not verify: empty, not a JWT, bad signature, wrong claims. */
    REFUSED("refused");

    companion object {
        fun of(result: Result<AppFailure, VerifiedSession>): AuthVerdict = when (result) {
            is Result.Success -> VALID
            is Result.Failure -> when (val error = result.error) {
                AppFailure.AuthError.MissingToken -> NONE
                is AppFailure.AuthError.ConvertTokenError ->
                    if (error.errorCode == SignOutReason.EXPIRED_TOKEN.code) EXPIRED else REFUSED
                else -> REFUSED
            }
        }
    }
}

internal val AUTH_VERDICT = AttributeKey<AuthVerdict>("SeamAuthVerdict")

/**
 * Both redirects go through [redirectClientOrBrowser] (MCO-590). A plain 302 to an HTMX request is
 * followed inside the fetch, and htmx swaps the whole sign-in or sign-out page into whatever
 * `hx-target` the button named — so a session that expires on an open page turned the next click
 * into a brand bar inside a list row.
 */
val AuthPlugin = createRouteScopedPlugin("AuthPlugin") {
    onUnansweredCall {
        val path = it.request.path()
        if (path in AUTH_EXEMPT_PATHS || AUTH_EXEMPT_PREFIXES.any { prefix -> path.startsWith(prefix) }) {
            return@onUnansweredCall
        }
        val result = pipelineResult<AppFailure, VerifiedSession> {
            val token = GetTokenStep(AUTH_COOKIE).run(it.request.cookies)
            VerifySessionStep(ISSUER).run(token)
        }
        it.attributes.put(AUTH_VERDICT, AuthVerdict.of(result))
        if (result is Result.Success) {
            // The roles claim is not authority (MCO-638): the database's answer replaces it before
            // any plugin or handler reads the user, then the session is refreshed if it is due.
            it.refreshSessionIfDue(it.storeVerifiedSession(result.value))
            return@onUnansweredCall
        }
        // No player, or a cookie that does not verify: on a readable route the page is drawn
        // signed out. The cookie is left alone, as `currentUserOrNull` leaves it; the next route
        // that needs a player clears it and redirects.
        if (it.isReadableSignedOut()) return@onUnansweredCall
        if (result is Result.Failure && (result.error is AppFailure.Redirect || result.error is AppFailure.AuthError.ConvertTokenError)) {
            it.response.cookies.removeToken(it.getHost() ?: "false")
            val url = when (val error = result.error) {
                is AppFailure.Redirect -> error.toUrl()
                is AppFailure.AuthError.ConvertTokenError -> error.toRedirect().toUrl()
                else -> "/auth/sign-in"
            }
            it.redirectClientOrBrowser(url)
        } else if (result is Result.Failure && !path.contains("/auth/sign-in") && !path.contains("/auth/sign-out") && !path.contains("/oidc")) {
            it.redirectClientOrBrowser(signInRedirectUrl(it.pageUri()))
        }
    }
}
