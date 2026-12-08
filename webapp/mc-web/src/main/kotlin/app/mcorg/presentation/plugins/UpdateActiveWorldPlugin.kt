package app.mcorg.presentation.plugins

import app.mcorg.pipeline.auth.commonsteps.VerifiedSession
import app.mcorg.presentation.security.getSessionOrNull
import app.mcorg.presentation.security.isPrefetch
import app.mcorg.presentation.security.reissueSession
import app.mcorg.presentation.utils.getUser
import io.ktor.server.application.createRouteScopedPlugin
import java.time.Instant

/**
 * Points the session at the world being opened, so the next sign-in-less visit to `/worlds`
 * lands there. A GET with a side effect, so a prefetch does not do it (MCO-632, folded into
 * MCO-638): a hovered link must not move the person's active world.
 *
 * Re-mints through [reissueSession], the same as the daily refresh: claims from the database,
 * `auth_time` carried over. It used to copy the old token's claims with a fresh expiry, which
 * kept a revoked role alive for as long as the person kept switching worlds.
 */
val UpdateActiveWorldPlugin = createRouteScopedPlugin("UpdateActiveWorldPlugin") {
    onUnansweredCall { call ->
        if (call.isPrefetch()) return@onUnansweredCall
        val worldId = call.parameters["worldId"]?.toIntOrNull() ?: return@onUnansweredCall
        val session = call.getSessionOrNull() ?: VerifiedSession(call.getUser(), null, null)
        if (session.profile.activeWorldId == worldId) return@onUnansweredCall
        val now = Instant.now()
        // A token from before `auth_time` existed: its own iat is the best bound there is.
        val authTime = session.authTime ?: session.issuedAt ?: now
        call.reissueSession(session, authTime, worldId, now)
    }
}
