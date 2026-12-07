package app.mcorg.pipeline.auth

import app.mcorg.pipeline.failure.SignInError
import app.mcorg.config.AppConfig
import app.mcorg.domain.Local
import app.mcorg.domain.Production
import app.mcorg.domain.Test
import app.mcorg.pipeline.pipeline
import app.mcorg.pipeline.auth.commonsteps.ConvertTokenStep
import app.mcorg.pipeline.auth.commonsteps.GetTokenStep
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.pipeline.failure.SignOutReason
import app.mcorg.presentation.consts.AUTH_COOKIE
import app.mcorg.presentation.consts.ISSUER
import app.mcorg.presentation.security.encodeOAuthState
import app.mcorg.presentation.security.newOAuthNonce
import app.mcorg.presentation.security.safeRedirectPath
import app.mcorg.presentation.security.setOAuthNonce
import app.mcorg.presentation.templated.landing.landingPage
import app.mcorg.presentation.utils.getHost
import app.mcorg.presentation.utils.respondHtml
import io.ktor.server.application.*
import io.ktor.server.response.*
import java.net.URLEncoder

suspend fun ApplicationCall.handleGetSignIn() {
    // Validated once here so every downstream use — the landing page's sign-in URL, the OAuth
    // state, and the post-sign-in redirect below — carries the same same-origin guarantee
    // (MCO-352). `null` rather than the default when absent, so the "/worlds" and "/" defaults
    // each branch keeps below still apply.
    val customRedirectPath = parameters["redirect_to"]?.let { safeRedirectPath(it) }
    val requestedUsername = when (AppConfig.env) {
        Production -> null
        else -> parameters["username"]
    }

    pipeline(
        onSuccess = { url: String -> respondRedirect(url) },
        onFailure = { error: AppFailure ->
            when(error) {
                is AppFailure.AuthError.MissingToken -> respondHtml(
                    landingPage(
                        getSignInUrl(customRedirectPath ?: "/", requestedUsername),
                        SignInError.fromCode(parameters["error"]),
                    )
                )
                is AppFailure.AuthError.ConvertTokenError -> respondRedirect(error.toRedirect().toUrl())
                else -> respondRedirect(SignOutReason.INTERNAL_ERROR.url)
            }
        }
    ) {
        val token = GetTokenStep(AUTH_COOKIE).run(request.cookies)
        ConvertTokenStep(ISSUER).run(token)
        customRedirectPath ?: "/worlds"
    }
}

/**
 * `GET /auth/sign-in/microsoft`: the sign-in button's target. Mints the OAuth nonce and sends the
 * browser on to Microsoft.
 *
 * The nonce used to be minted while the sign-in page was drawn, as a side effect of building the
 * button's href (MCO-437). The cookie holds one value, so every later render — a second tab, a
 * speculative prefetch, an HTMX request `AuthPlugin` bounced to `/auth/sign-in` — replaced it, and
 * a sign-in already under way at Microsoft came back to `invalid_state`. Minting on the click
 * means only another *click* can replace it, and that is a second sign-in, which then wins.
 */
suspend fun ApplicationCall.handleStartMicrosoftSignIn() {
    val redirectPath = safeRedirectPath(parameters["redirect_to"], fallback = "/")
    if (AppConfig.skipMicrosoftSignIn) {
        // Not a door on this deployment: the sign-in page offers whichever one is.
        respondRedirect("/auth/sign-in?redirect_to=${encode(redirectPath)}")
        return
    }

    // state carries a nonce alongside the redirect path, with its twin in a short-lived cookie
    // (MCO-355). The callback requires both and rejects a mismatch before spending the code, which
    // is what stops an attacker feeding a victim their own authorization code.
    val nonce = newOAuthNonce()
    response.cookies.setOAuthNonce(nonce)
    respondRedirect(microsoftAuthorizeUrl(encodeOAuthState(nonce, redirectPath)))
}

private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")

private fun getSignInUrl(redirectPath: String = "/", requestedUsername: String?): String {
    return if (AppConfig.skipMicrosoftSignIn) {
        when (AppConfig.env) {
            Local -> "/auth/oidc/demo-redirect?redirect_to=${encode(redirectPath)}${if (requestedUsername != null) "&username=${encode(requestedUsername)}" else ""}"
            Test -> "/auth/oidc/demo-redirect?redirect_to=${encode(redirectPath)}&username=${encode(requestedUsername ?: "random")}"
            Production -> SignOutReason.MISCONFIGURED.url
        }
    } else "/auth/sign-in/microsoft?redirect_to=${encode(redirectPath)}"
}

private fun ApplicationCall.microsoftAuthorizeUrl(state: String): String {
    val clientId = AppConfig.microsoftClientId
    val redirectUrl = microsoftRedirectUri(AppConfig.env, getHost(), AppConfig.port)

    return "${AppConfig.microsoftLoginBaseUrl}/consumers/oauth2/v2.0/authorize?response_type=code&scope=openid,XboxLive.signin&client_id=$clientId&redirect_uri=$redirectUrl&state=${encode(state)}"
}
