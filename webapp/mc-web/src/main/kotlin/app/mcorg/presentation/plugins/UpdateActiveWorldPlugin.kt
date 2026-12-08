package app.mcorg.presentation.plugins

import app.mcorg.presentation.security.getSessionOrNull
import app.mcorg.presentation.security.isPrefetch
import app.mcorg.presentation.security.reissueSession
import io.ktor.server.application.createRouteScopedPlugin

/**
 * Points the session at the world being opened, so the next sign-in-less visit to `/worlds`
 * lands there. A GET with a side effect, so a prefetch does not do it (MCO-632, folded into
 * MCO-638): a hovered link must not move the person's active world. The cost: a world opened
 * from a prefetched page, with no second request, is not remembered. Landing on the previous
 * world next time is harmless; moving to one the person only hovered is not.
 *
 * Re-mints through [reissueSession], the same as the daily refresh: claims from the database,
 * `auth_time` carried over. It used to copy the old token's claims with a fresh expiry, which
 * kept a revoked role alive for as long as the person kept switching worlds.
 */
val UpdateActiveWorldPlugin = createRouteScopedPlugin("UpdateActiveWorldPlugin") {
    onUnansweredCall { call ->
        if (call.isPrefetch()) return@onUnansweredCall
        val worldId = call.parameters["worldId"]?.toIntOrNull() ?: return@onUnansweredCall
        val session = call.getSessionOrNull() ?: return@onUnansweredCall
        if (session.profile.activeWorldId == worldId) return@onUnansweredCall
        // Null only for a token with neither `auth_time`, `iat` nor `exp`, which Seam never minted.
        val authTime = session.authTime ?: return@onUnansweredCall
        call.reissueSession(session, authTime, worldId)
    }
}
