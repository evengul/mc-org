package app.mcorg.presentation.plugins

import app.mcorg.domain.model.user.TokenProfile
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.auth.commonsteps.VerifiedSession
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.pipeline.failure.AppFailure.AuthError.ConvertTokenError
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

/** MCO-828: what AuthPlugin's result becomes on the `inbound` line's `auth=`. */
class AuthVerdictTest {
    private fun failure(error: AppFailure): Result<AppFailure, VerifiedSession> = Result.failure(error)

    @Test
    fun `no cookie is none`() {
        assertEquals(AuthVerdict.NONE, AuthVerdict.of(failure(AppFailure.AuthError.MissingToken)))
    }

    @Test
    fun `a verified session is valid`() {
        val session = VerifiedSession(TokenProfile(1, "uuid", "name", "name", emptyList(), null), null, null)
        assertEquals(AuthVerdict.VALID, AuthVerdict.of(Result.success(session)))
    }

    @Test
    fun `an expired token is expired`() {
        assertEquals(AuthVerdict.EXPIRED, AuthVerdict.of(failure(ConvertTokenError.expiredToken())))
    }

    @Test
    fun `every other token failure is refused`() {
        listOf(
            ConvertTokenError.invalidToken(),
            ConvertTokenError.missingClaim("roles"),
            ConvertTokenError.incorrectClaim("iss", "elsewhere"),
            ConvertTokenError.conversionError(),
        ).forEach { assertEquals(AuthVerdict.REFUSED, AuthVerdict.of(failure(it)), it.toString()) }
    }
}
