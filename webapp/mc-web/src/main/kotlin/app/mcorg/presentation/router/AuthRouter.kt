package app.mcorg.presentation.router

import app.mcorg.pipeline.auth.handleGetSignIn
import app.mcorg.pipeline.auth.handleDemoSignIn
import app.mcorg.pipeline.auth.handleSignIn
import app.mcorg.pipeline.auth.handleSignInPassThrough
import app.mcorg.pipeline.auth.handleStartMicrosoftSignIn
import app.mcorg.presentation.handler.*
import app.mcorg.presentation.plugins.SeamRateLimit
import app.mcorg.presentation.plugins.rateLimited
import io.ktor.server.routing.*

fun Route.authRouter() {
    // Not limited: a JWT check and a page, and AuthPlugin sends every signed-out request here.
    get("/sign-in") {
        call.handleGetSignIn()
    }
    // Not limited either: a random value, a cookie and a redirect. Mints the OAuth nonce on the
    // click rather than on every render of the page above (MCO-437).
    get("/sign-in/microsoft") {
        call.handleStartMicrosoftSignIn()
    }
    get("/sign-out") {
        call.handleGetSignOut()
    }
    // Not limited: Microsoft's redirect URI only renders "Signing you in…" and forwards to the
    // chain below, which is the request that spends the code (MCO-772).
    get("/oidc/microsoft-redirect") {
        call.handleSignInPassThrough()
    }
    // The callbacks are where an anonymous caller costs something (MCO-274).
    rateLimited(SeamRateLimit.SIGN_IN) {
        get("/oidc/microsoft-complete") {
            call.handleSignIn()
        }
        get("/oidc/demo-redirect") {
            call.handleDemoSignIn()
        }
    }
}