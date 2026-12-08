package app.mcorg.presentation.security

import app.mcorg.pipeline.Result
import app.mcorg.pipeline.auth.commonsteps.AddCookieStep
import app.mcorg.pipeline.auth.commonsteps.CreateTokenStep
import app.mcorg.pipeline.auth.commonsteps.GetGlobalRolesStep
import app.mcorg.pipeline.auth.commonsteps.GetSessionProfileStep
import app.mcorg.pipeline.auth.commonsteps.VerifiedSession
import app.mcorg.presentation.utils.getHost
import app.mcorg.presentation.utils.storeUser
import io.ktor.server.application.ApplicationCall
import io.ktor.util.AttributeKey
import java.time.Instant
import java.time.temporal.ChronoUnit

private val SessionKey = AttributeKey<VerifiedSession>("session")

fun ApplicationCall.storeSession(session: VerifiedSession) {
    attributes.put(SessionKey, session)
    storeUser(session.profile)
}

fun ApplicationCall.getSessionOrNull(): VerifiedSession? = attributes.getOrNull(SessionKey)

/**
 * A request the browser made ahead of a navigation the person may never make (MCO-632, MCO-638):
 * Speculation Rules and `<link rel=prefetch>` send `Sec-Purpose: prefetch` (or `prefetch;prerender`),
 * older Chromium `Purpose: prefetch`. A GET with a side effect skips it on such a request; the
 * real navigation, if it comes, does it then.
 */
fun ApplicationCall.isPrefetch(): Boolean = listOf("Sec-Purpose", "Purpose").any { header ->
    request.headers.getAll(header)?.any { it.contains("prefetch", ignoreCase = true) } == true
}

/** Set when [storeVerifiedSession] could not read the roles: nothing may be minted from them. */
private val RolesUnavailable = AttributeKey<Unit>("RolesUnavailable")

/**
 * Stores [verified] with its `roles` replaced by what the database holds now (MCO-638): the claim
 * in the token can be days old and is not authority. When the lookup fails the roles are empty,
 * the least privilege, and the call is marked so [reissueSession] mints nothing from them; the
 * ban check after it fails closed on the same failure.
 */
suspend fun ApplicationCall.storeVerifiedSession(verified: VerifiedSession): VerifiedSession {
    val roles = when (val stored = GetGlobalRolesStep.process(verified.profile.id)) {
        is Result.Success -> stored.value.asClaim()
        is Result.Failure -> {
            attributes.put(RolesUnavailable, Unit)
            emptyList()
        }
    }
    val session = verified.copy(profile = verified.profile.copy(roles = roles))
    storeSession(session)
    return session
}

/**
 * Re-mints the session once its token is a day old ([SessionPolicy.refreshDue]). A token from
 * before `auth_time` existed is not refreshed, and neither is a prefetch.
 */
suspend fun ApplicationCall.refreshSessionIfDue(session: VerifiedSession, now: Instant = Instant.now()) {
    val authTime = session.authTime ?: return
    val issuedAt = session.issuedAt ?: return
    if (isPrefetch() || !SessionPolicy.refreshDue(issuedAt, now)) return
    reissueSession(session, authTime, session.profile.activeWorldId, now)
}

/**
 * Mints a new token for [session] and sets it as the cookie: the one way a session is re-minted
 * after sign-in, used by the daily refresh and by `UpdateActiveWorldPlugin`.
 *
 * The claims come from the database, not the old token: roles are expected to have been replaced
 * by [storeVerifiedSession] already, and the username is re-read here. [authTime] is carried over, so
 * the absolute cap holds. Nothing is set when the user is gone or banned, a read fails, or the
 * cap has passed; the request goes on with the session it came with.
 *
 * Two re-mints in one request (the daily refresh, then a world switch) set the cookie twice; the
 * browser keeps the last, which is the one with the new world.
 */
suspend fun ApplicationCall.reissueSession(
    session: VerifiedSession,
    authTime: Instant,
    activeWorldId: Int?,
    now: Instant = Instant.now(),
): VerifiedSession? {
    if (!authTime.plus(SessionPolicy.ABSOLUTE_CAP).isAfter(now)) return null
    // Not from roles we could not read, and not for a banned player on the response that refuses them.
    if (attributes.contains(RolesUnavailable) || session.profile.isBanned) return null
    val stored = GetSessionProfileStep.process(session.profile.id).getOrNull() ?: return null
    val profile = session.profile.copy(
        uuid = stored.uuid,
        minecraftUsername = stored.minecraftUsername,
        displayName = stored.minecraftUsername,
        activeWorldId = activeWorldId,
    )
    val minted = CreateTokenStep.mint(profile, authTime, now).getOrNull() ?: return null
    AddCookieStep(response.cookies, getHost() ?: "false", minted.expiresAt).process(minted.token)
    val reissued = VerifiedSession(profile, now.truncatedTo(ChronoUnit.SECONDS), authTime.truncatedTo(ChronoUnit.SECONDS))
    storeSession(reissued)
    return reissued
}
