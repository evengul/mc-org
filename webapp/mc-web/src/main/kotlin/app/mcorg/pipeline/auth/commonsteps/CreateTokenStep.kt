package app.mcorg.pipeline.auth.commonsteps

import app.mcorg.domain.model.user.TokenProfile
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.presentation.consts.ISSUER
import app.mcorg.presentation.security.JwtHelper
import app.mcorg.presentation.security.SessionPolicy
import app.mcorg.presentation.security.algorithm
import com.auth0.jwt.JWT
import org.slf4j.LoggerFactory
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.*

/** A signed session token and the moment it stops being accepted, which the cookie copies. */
data class MintedSession(val token: String, val expiresAt: Instant)

/** The claim holding when the sign-in a token descends from happened (MCO-638). Never moved by a refresh. */
const val AUTH_TIME_CLAIM = "auth_time"

/**
 * Mints a session token. [process] is a fresh sign-in: `auth_time` is now. [mint] is a refresh,
 * which carries the original `auth_time` so the absolute cap in [SessionPolicy] cannot be extended
 * by refreshing.
 */
data object CreateTokenStep : Step<TokenProfile, AppFailure.AuthError.CouldNotCreateToken, String> {
    override suspend fun process(input: TokenProfile): Result<AppFailure.AuthError.CouldNotCreateToken, String> {
        val now = Instant.now()
        return mint(input, authTime = now, now = now).map { it.token }
    }

    /** JWT times are whole seconds, so both are truncated before they are written or compared. */
    fun mint(
        profile: TokenProfile,
        authTime: Instant,
        now: Instant = Instant.now(),
    ): Result<AppFailure.AuthError.CouldNotCreateToken, MintedSession> {
        val issuedAt = now.truncatedTo(ChronoUnit.SECONDS)
        val signedInAt = authTime.truncatedTo(ChronoUnit.SECONDS)
        val expiresAt = SessionPolicy.expiresAt(signedInAt, issuedAt)
        return try {
            val builder = JWT.create()
                .withAudience(JwtHelper.AUDIENCE)
                .withIssuer(ISSUER)
                .withClaim("sub", profile.id)
                .withClaim("minecraft_username", profile.minecraftUsername)
                .withClaim("minecraft_uuid", profile.uuid)
                .withClaim("display_name", profile.displayName)
                .withClaim("roles", profile.roles)
                .withIssuedAt(Date.from(issuedAt))
                .withClaim(AUTH_TIME_CLAIM, Date.from(signedInAt))
                .withExpiresAt(Date.from(expiresAt))
            profile.activeWorldId?.let { builder.withClaim("active_world_id", it) }
            Result.success(MintedSession(builder.sign(JwtHelper.algorithm()), expiresAt))
        } catch (e: Exception) {
            LoggerFactory.getLogger(CreateTokenStep.javaClass)
                .error("Could not create JWT token for user ${profile.minecraftUsername} (${profile.id})", e)
            Result.failure(AppFailure.AuthError.CouldNotCreateToken)
        }
    }
}
