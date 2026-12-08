package app.mcorg.api

import app.mcorg.config.AppConfig
import app.mcorg.domain.Production
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.auth.commonsteps.IsUserBannedStep
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.presentation.plugins.onUnansweredCall
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.createRouteScopedPlugin
import io.ktor.server.request.header
import io.ktor.util.AttributeKey

private val API_USER_ID_KEY = AttributeKey<Int>("apiUserId")
private val API_TOKEN_HASH_KEY = AttributeKey<String>("apiTokenHash")

/** The authenticated user id for a bearer-gated `/api/v1` call. */
fun ApplicationCall.getApiUserId(): Int = attributes[API_USER_ID_KEY]

/** The hash of the presented bearer token (used e.g. to revoke it). */
fun ApplicationCall.getApiTokenHash(): String = attributes[API_TOKEN_HASH_KEY]

/**
 * Route-scoped bearer gate for the mod-facing JSON API (MCO-236). Reads `Authorization: Bearer
 * <token>`, hashes it (SHA-256), and looks up a live [api_token] row (not revoked, not expired).
 * On success it stores the resolved user id (and token hash) on the call and best-effort bumps
 * `last_used_at`. Fails closed with a JSON 401 on any missing/invalid/expired/revoked token, and
 * with a 503 when the lookup itself errors.
 *
 * Modelled on [app.mcorg.presentation.plugins.MachineEndpointAuthPlugin]; the `/api/v1` prefix is
 * JWT-exempt (see AuthPlugin's allowlist) so this is the only gate on these routes.
 */
val ApiBearerAuthPlugin = createRouteScopedPlugin("ApiBearerAuthPlugin") {
    onUnansweredCall { call ->
        val header = call.request.header("Authorization")
        val token = header?.takeIf { it.startsWith("Bearer ", ignoreCase = true) }
            ?.substring(7)?.trim()
            ?.takeIf { it.isNotEmpty() }
        if (token == null) {
            call.respondApiError(HttpStatusCode.Unauthorized, "invalid_token", "Missing or malformed bearer token")
            return@onUnansweredCall
        }
        val hash = ApiCrypto.sha256Hex(token)
        when (val lookup = LookupApiTokenUserStep.process(hash)) {
            is Result.Success -> {
                val userId = lookup.value
                // Ban gate: the API is mounted outside the HTML app's BannedPlugin, so enforce the
                // same global ban here (shared lookup + cache). Banned accounts get 403, not 401.
                if (call.refusedByBanGate(userId)) return@onUnansweredCall
                if (call.refusedByDemoGate(userId)) return@onUnansweredCall
                call.attributes.put(API_USER_ID_KEY, userId)
                call.attributes.put(API_TOKEN_HASH_KEY, hash)
                // Best-effort; a failed touch must not reject an otherwise valid request.
                TouchApiTokenStep.process(hash)
            }
            is Result.Failure -> call.respondTokenLookupFailure(lookup.error)
        }
    }
}

/**
 * Answers a token lookup that found no live token with `401 invalid_token`, which the mod reads as
 * "re-link". Any other failure is a database error, and gets `503 unavailable` instead (MCO-806):
 * the token may well be valid, and telling the operator to throw it away over a blip is wrong.
 * Same posture as [refusedByBanGate] and [refusedByDemoGate].
 */
private suspend fun ApplicationCall.respondTokenLookupFailure(error: AppFailure.DatabaseError) =
    if (error is AppFailure.DatabaseError.NotFound) {
        respondApiError(HttpStatusCode.Unauthorized, "invalid_token", "Invalid, expired, or revoked token")
    } else {
        respondApiError(HttpStatusCode.ServiceUnavailable, "unavailable", "Could not verify the token; try again")
    }

/**
 * The ban gate both bearer plugins share. Answers the call and returns true when the user is
 * banned (403), or when the lookup could not say (503).
 *
 * Fails closed (MCO-275): a lookup that errors refuses the request rather than letting a possibly
 * banned user through. The refusal is a 503 `unavailable`, never the 403 `forbidden` a ban gets,
 * because the failure is ours and the mod should retry rather than tell the player they are
 * banned. Same posture and wording as [refusedByDemoGate]; the HTML app's `BannedPlugin`
 * applies the same policy, with the same 503.
 */
private suspend fun ApplicationCall.refusedByBanGate(
    userId: Int,
    bannedMessage: String = "This account is banned",
): Boolean =
    when (val banned = IsUserBannedStep.process(userId)) {
        is Result.Success -> {
            if (banned.value) respondApiError(HttpStatusCode.Forbidden, "forbidden", bannedMessage)
            banned.value
        }
        is Result.Failure -> {
            respondApiError(HttpStatusCode.ServiceUnavailable, "unavailable", "Could not verify account status; try again")
            true
        }
    }

private const val REPORTER_MINTER_BANNED =
    "The admin who minted this reporter token is banned; ask another admin to mint a new one"

private val REPORTER_WORLD_ID_KEY = AttributeKey<Int>("reporterWorldId")
private val REPORTER_TOKEN_ID_KEY = AttributeKey<Long>("reporterTokenId")

/** The world a reporter token speaks for, or null when the caller authenticated as a player. */
fun ApplicationCall.getReporterWorldId(): Int? = attributes.getOrNull(REPORTER_WORLD_ID_KEY)

/** The reporter token's row id, for stamping last-seen and version after a push. */
fun ApplicationCall.getReporterTokenId(): Long? = attributes.getOrNull(REPORTER_TOKEN_ID_KEY)

/** The authenticated user id, or null when the caller authenticated as a reporter. */
fun ApplicationCall.getApiUserIdOrNull(): Int? = attributes.getOrNull(API_USER_ID_KEY)

/**
 * Gate for the reporter endpoints (MCO-532). Accepts **either** kind of credential, because two
 * genuinely different things sweep containers:
 *
 * - a **reporter token**, which a dedicated server's operator holds. It is world-scoped and
 *   least-privilege by construction (see `V2_68_0`), and its world is fixed by the token.
 * - a **player token**, which is the singleplayer path. There is no server operator in
 *   singleplayer, so the integrated server's sweep pushes as the player. That caller must name the
 *   world and must be a member of it — checked by the handler, which is where world membership can
 *   be checked at all.
 *
 * A reporter token still authenticates *nothing else*: [ApiBearerAuthPlugin] resolves hashes
 * against `api_token`, and a reporter's hash is in `reporter_token`, so every player route rejects
 * it without having to know this plugin exists.
 */
val ApiReporterAuthPlugin = createRouteScopedPlugin("ApiReporterAuthPlugin") {
    onUnansweredCall { call ->
        val header = call.request.header("Authorization")
        val token = header?.takeIf { it.startsWith("Bearer ", ignoreCase = true) }
            ?.substring(7)?.trim()
            ?.takeIf { it.isNotEmpty() }
        if (token == null) {
            call.respondApiError(HttpStatusCode.Unauthorized, "invalid_token", "Missing or malformed bearer token")
            return@onUnansweredCall
        }
        val hash = ApiCrypto.sha256Hex(token)

        // Reporter first: it is the common case, and it settles the world without a lookup.
        when (val reporter = LookupReporterTokenStep.process(hash)) {
            is Result.Success -> {
                // A ban stops the tokens its user minted (MCO-791); a demotion does not (MCO-556).
                // A demoted admin is still a trusted member of the world, a banned user is not. A
                // token whose minter was deleted has nobody left to ban, and keeps working, as
                // `V2_68_0` intends.
                val minterId = reporter.value.minterId
                // The message names the minter: the server operator reading it in the reporter's
                // status is not necessarily the banned user.
                if (minterId != null && call.refusedByBanGate(minterId, REPORTER_MINTER_BANNED)) {
                    return@onUnansweredCall
                }
                call.attributes.put(REPORTER_WORLD_ID_KEY, reporter.value.worldId)
                call.attributes.put(REPORTER_TOKEN_ID_KEY, reporter.value.tokenId)
                return@onUnansweredCall
            }
            // No live reporter token: it may be a player token. Anything else is a database error,
            // and a fall-through would end in a 401 that tells the operator to re-link.
            is Result.Failure -> if (reporter.error !is AppFailure.DatabaseError.NotFound) {
                call.respondTokenLookupFailure(reporter.error)
                return@onUnansweredCall
            }
        }

        // Otherwise a player token, with the same ban gate the player routes apply.
        when (val lookup = LookupApiTokenUserStep.process(hash)) {
            is Result.Success -> {
                val userId = lookup.value
                if (call.refusedByBanGate(userId)) return@onUnansweredCall
                if (call.refusedByDemoGate(userId)) return@onUnansweredCall
                call.attributes.put(API_USER_ID_KEY, userId)
                call.attributes.put(API_TOKEN_HASH_KEY, hash)
                TouchApiTokenStep.process(hash)
            }
            is Result.Failure -> call.respondTokenLookupFailure(lookup.error)
        }
    }
}

/**
 * The demo gate both bearer plugins share, run at authentication so that every bearer-gated route
 * is covered, including one added later (MCO-406). Mirrors the HTML app's
 * [app.mcorg.presentation.plugins.DemoUserPlugin]: in Production a demo user is refused
 * everything, reads included, because demo sign-in answers 404 there and such an account should
 * not exist. Off in TEST and Local, where the demo user is how a preview or a worktree is driven.
 *
 * It lives here rather than as a plugin installed per route group because a group that forgets a
 * per-group gate admits a demo user silently; a group cannot forget authentication.
 *
 * **Fails closed on a database error.** A lookup that errors refuses the call with 503, as the ban
 * gate does: when we cannot tell whether this is a demo user, the answer is no.
 */
private suspend fun ApplicationCall.refusedByDemoGate(userId: Int): Boolean {
    if (AppConfig.env != Production) return false
    return when (val demo = IsDemoUserStep.process(userId)) {
        is Result.Success -> {
            if (demo.value) respondApiError(HttpStatusCode.Forbidden, "forbidden", "The demo account is not available here")
            demo.value
        }
        is Result.Failure -> {
            respondApiError(HttpStatusCode.ServiceUnavailable, "unavailable", "Could not verify account status; try again")
            true
        }
    }
}
