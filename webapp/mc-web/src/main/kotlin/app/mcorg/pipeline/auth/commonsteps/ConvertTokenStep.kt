package app.mcorg.pipeline.auth.commonsteps

import app.mcorg.domain.model.user.TokenProfile
import app.mcorg.logging.describeWithoutMessages
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.presentation.consts.ISSUER
import app.mcorg.presentation.security.JwtHelper
import app.mcorg.presentation.security.algorithm
import com.auth0.jwt.JWT
import com.auth0.jwt.exceptions.*
import org.slf4j.LoggerFactory
import java.time.Duration
import java.time.Instant

/**
 * A verified session token: the player, and the two times the refresh needs (MCO-638).
 *
 * A token minted before `auth_time` existed has neither it nor `iat`, only an `exp` 8 hours after
 * it was minted. Its [authTime] is that moment, `exp` minus [LEGACY_TOKEN_LIFETIME]: no later than
 * the sign-in it came from would allow, so a world switch re-mints it with a cap that is not
 * counted from now. Its [issuedAt] is null, so the daily refresh leaves it alone.
 */
data class VerifiedSession(
    val profile: TokenProfile,
    val issuedAt: Instant?,
    val authTime: Instant?,
)

/** How long a session token lived before MCO-638. */
private val LEGACY_TOKEN_LIFETIME: Duration = Duration.ofHours(8)

/** The player in a session token. [VerifySessionStep] when the token's times are needed too. */
data class ConvertTokenStep(val issuer: String = ISSUER) : Step<String, AppFailure.AuthError.ConvertTokenError, TokenProfile> {
    override suspend fun process(input: String): Result<AppFailure.AuthError.ConvertTokenError, TokenProfile> =
        VerifySessionStep(issuer).process(input).map { it.profile }
}

data class VerifySessionStep(val issuer: String = ISSUER) : Step<String, AppFailure.AuthError.ConvertTokenError, VerifiedSession> {
    override suspend fun process(input: String): Result<AppFailure.AuthError.ConvertTokenError, VerifiedSession> {
        val logger = LoggerFactory.getLogger(ConvertTokenStep::class.java)

        if (input.trim().isBlank()) {
            return Result.failure(AppFailure.AuthError.ConvertTokenError.invalidToken())
        }

        val jwt = try {
            JWT.require(JwtHelper.algorithm())
                .withIssuer(issuer)
                .withAudience(JwtHelper.AUDIENCE)
                .withClaimPresence("sub")
                .withClaimPresence("minecraft_username")
                .withClaimPresence("minecraft_uuid")
                .withClaimPresence("display_name")
                .withClaimPresence("roles")
                .acceptLeeway(3L)
                .build()
                .verify(input)
        } catch (e: Exception) {
            return when(e) {
                // A cookie that is not a JWT at all: anyone can send one to /privacy or a 404, so it
                // is an invalid token, not an error worth a stack trace (documentation/logging.md).
                is JWTDecodeException,
                is AlgorithmMismatchException,
                is SignatureVerificationException -> Result.failure(AppFailure.AuthError.ConvertTokenError.invalidToken())
                is TokenExpiredException -> Result.failure(AppFailure.AuthError.ConvertTokenError.expiredToken())
                is MissingClaimException -> Result.failure(AppFailure.AuthError.ConvertTokenError.missingClaim(e.claimName))
                is IncorrectClaimException -> Result.failure(AppFailure.AuthError.ConvertTokenError.incorrectClaim(e.claimName, e.claimValue.asString()))
                // Never attach `e` or its message: java-jwt's parser echoes the decoded header or
                // payload, which is text the cookie's sender chose (documentation/logging.md).
                is JWTVerificationException -> {
                    logger.info("Could not convert token: {}", e::class.simpleName)
                    Result.failure(AppFailure.AuthError.ConvertTokenError.conversionError())
                }
                else -> {
                    // Not a token java-jwt refused, so likely ours (the secret, a claim we read wrongly).
                    logger.error("Could not convert token: {}", e.describeWithoutMessages())
                    Result.failure(AppFailure.AuthError.ConvertTokenError.conversionError())
                }
            }
        }

        val profile = TokenProfile(
            jwt.getClaim("sub").asInt(),
            jwt.getClaim("minecraft_uuid").asString(),
            jwt.getClaim("minecraft_username").asString(),
            jwt.getClaim("display_name").asString(),
            jwt.getClaim("roles").asList(String::class.java) ?: emptyList(),
            jwt.getClaim("active_world_id").asInt()
        )
        return Result.success(VerifiedSession(
            profile = profile,
            issuedAt = jwt.issuedAtAsInstant,
            authTime = jwt.getClaim(AUTH_TIME_CLAIM).asDate()?.toInstant()
                ?: jwt.issuedAtAsInstant
                ?: jwt.expiresAtAsInstant?.minus(LEGACY_TOKEN_LIFETIME),
        ))
    }
}
