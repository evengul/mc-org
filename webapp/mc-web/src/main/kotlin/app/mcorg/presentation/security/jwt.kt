package app.mcorg.presentation.security

import app.mcorg.config.AppConfig
import com.auth0.jwt.algorithms.Algorithm

const val EIGHT_HOURS = 8 * 60 * 60 * 1000

class JwtHelper {
    companion object {
        const val AUDIENCE = "seam-webapp"
    }
}

/**
 * The one algorithm session tokens are signed and verified with: HMAC-SHA256 over [AppConfig.jwtSecret].
 *
 * Symmetric, because the signer ([app.mcorg.pipeline.auth.commonsteps.CreateTokenStep]) and the only
 * verifier ([app.mcorg.pipeline.auth.commonsteps.ConvertTokenStep]) are the same process; nothing else
 * reads the cookie. That also keeps it off factoring and discrete log, which a quantum computer breaks
 * and HMAC does not rest on (MCO-639). The verifier is built from this same [Algorithm], so a token
 * whose header names any other algorithm is refused rather than checked with it.
 */
fun JwtHelper.Companion.algorithm(): Algorithm = Algorithm.HMAC256(AppConfig.jwtSecret)
