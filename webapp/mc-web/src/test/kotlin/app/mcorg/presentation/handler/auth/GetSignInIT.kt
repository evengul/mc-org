package app.mcorg.presentation.handler.auth

import app.mcorg.config.AppConfig
import app.mcorg.domain.Local
import app.mcorg.domain.Test as TestEnv
import app.mcorg.pipeline.auth.commonsteps.CreateTokenStep
import app.mcorg.pipeline.failure.SignInError
import app.mcorg.presentation.consts.AUTH_COOKIE
import app.mcorg.presentation.plugins.SeamRateLimit
import app.mcorg.presentation.router.authRouter
import app.mcorg.test.WithUser
import app.mcorg.test.postgres.DatabaseTestExtension
import io.ktor.client.request.cookie
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.route
import io.ktor.server.testing.testApplication
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import java.net.URLEncoder
import kotlin.test.assertFalse
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
@Tag("database")
class GetSignInIT : WithUser() {

    @Test
    fun `Redirects to home page when already signed in`() = testApplication {
        val client = createClient { followRedirects = false }
        routing {
            route("/auth") {
                authRouter()
            }
        }

        val response = client.get("/auth/sign-in") {
            val jwt = CreateTokenStep.process(user).getOrNull()!!
            cookie(AUTH_COOKIE, jwt)
        }
        assertEquals(HttpStatusCode.Found, response.status)
        assertEquals("/worlds", response.headers["Location"])
    }

    @Test
    fun `Redirects to given page when already signed in and redirect_to is set`() = testApplication {
        val client = createClient { followRedirects = false }
        routing {
            route("/auth") {
                authRouter()
            }
        }

        val response = client.get("/auth/sign-in?redirect_to=/worlds/some-page") {
            val jwt = CreateTokenStep.process(user).getOrNull()!!
            cookie(AUTH_COOKIE, jwt)
        }
        assertEquals(HttpStatusCode.Found, response.status)
        assertEquals("/worlds/some-page", response.headers["Location"])
    }

    @Test
    fun `Shows sign-in page when not signed in`() = testApplication {
        routing {
            route("/auth") {
                authRouter()
            }
        }

        val response = client.get("/auth/sign-in")
        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        assertContains(body, "Sign in with Microsoft")
    }

    @ParameterizedTest
    @EnumSource(SignInError::class)
    fun `Each sign-in error code shows its reason above the Microsoft button`(error: SignInError) = testApplication {
        routing { route("/auth") { authRouter() } }

        val response = client.get(error.url)
        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        assertContains(body, "id=\"sign-in-error\"")
        assertContains(body, error.message)
        assertTrue(body.indexOf(error.message) < body.indexOf("Sign in with Microsoft"), "reason must sit above the button")
        assertFalse(body.contains("landing-hero__tagline"), "the reason takes the tagline's place")
    }

    @Test
    fun `An unknown error code shows the generic reason and prints nothing from the URL`() = testApplication {
        routing { route("/auth") { authRouter() } }

        val response = client.get("/auth/sign-in?error=call_support_on_555-0100")
        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        assertContains(body, SignInError.GENERIC.message)
        assertFalse(body.contains("555-0100"), "the page must not echo the URL's text")
    }

    @Test
    fun `No error code shows no reason`() = testApplication {
        routing { route("/auth") { authRouter() } }

        listOf("/auth/sign-in", "/auth/sign-in?error=").forEach { url ->
            val body = client.get(url).bodyAsText()
            assertFalse(body.contains("sign-in-error"), url)
            assertContains(body, "landing-hero__tagline")
        }
    }

    @Test
    fun `The sign-in callback is limited per client, and the refusal is a page`() = testApplication {
        val client = createClient { followRedirects = false }
        routing {
            route("/auth") {
                authRouter()
            }
        }

        val statuses = (1..SeamRateLimit.SIGN_IN.limit).map { client.get("/auth/oidc/microsoft-complete").status }
        assertTrue(statuses.none { it == HttpStatusCode.TooManyRequests }, "got $statuses")

        val refused = client.get("/auth/oidc/microsoft-complete")
        assertEquals(HttpStatusCode.TooManyRequests, refused.status)
        assertContains(refused.bodyAsText(), "Too many requests")
    }

    @Test
    fun `The signing-in page on the redirect URI is not limited`() = testApplication {
        // It renders a page and spends nothing; the chain it forwards to is the limited request (MCO-772).
        val client = createClient { followRedirects = false }
        routing { route("/auth") { authRouter() } }

        val statuses = (1..SeamRateLimit.SIGN_IN.limit + 5).map { client.get("/auth/oidc/microsoft-redirect?code=c&state=s").status }
        assertTrue(statuses.all { it == HttpStatusCode.OK }, "got $statuses")
    }

    @Test
    fun `The sign-in page is not limited`() = testApplication {
        routing {
            route("/auth") {
                authRouter()
            }
        }

        val statuses = (1..SeamRateLimit.SIGN_IN.limit + 5).map { client.get("/auth/sign-in").status }
        assertTrue(statuses.all { it == HttpStatusCode.OK }, "got $statuses")
    }

    @Test
    fun `The demo sign-in link encodes the requested username on previews, as it does locally`() {
        // MCO-437: the Test branch interpolated `username` raw while the Local branch encoded it.
        val (savedEnv, savedSkip) = AppConfig.env to AppConfig.skipMicrosoftSignIn
        AppConfig.env = TestEnv
        AppConfig.skipMicrosoftSignIn = true
        try {
            testApplication {
                routing { route("/auth") { authRouter() } }

                val body = client.get("/auth/sign-in?username=${URLEncoder.encode("a b&redirect_to=//x", "UTF-8")}").bodyAsText()

                assertContains(body, "username=a+b%26redirect_to%3D%2F%2Fx\"")
            }
        } finally {
            AppConfig.env = savedEnv
            AppConfig.skipMicrosoftSignIn = savedSkip
        }
    }

    /** Runs [block] with Microsoft sign-in on, restoring the shared config after (MCO-379). */
    private fun withMicrosoftSignIn(skip: Boolean = false, block: () -> Unit) {
        val (savedEnv, savedSkip) = AppConfig.env to AppConfig.skipMicrosoftSignIn
        AppConfig.env = Local
        AppConfig.skipMicrosoftSignIn = skip
        try {
            block()
        } finally {
            AppConfig.env = savedEnv
            AppConfig.skipMicrosoftSignIn = savedSkip
        }
    }

    @Test
    fun `Starting a Microsoft sign-in is not limited either`() = withMicrosoftSignIn {
        // No database, no outbound call: a random value, a cookie and a redirect.
        testApplication {
            val client = createClient { followRedirects = false }
            routing { route("/auth") { authRouter() } }

            val responses = (1..SeamRateLimit.SIGN_IN.limit + 5).map { client.get("/auth/sign-in/microsoft") }
            assertTrue(responses.all { it.status == HttpStatusCode.Found }, "got ${responses.map { it.status }}")
            assertTrue(
                responses.all { it.headers["Location"]!!.contains("/oauth2/v2.0/authorize") },
                "every one should have gone on to Microsoft",
            )
        }
    }

    @Test
    fun `Starting a Microsoft sign-in where it is switched off goes back to the sign-in page`() =
        withMicrosoftSignIn(skip = true) {
            testApplication {
                val client = createClient { followRedirects = false }
                routing { route("/auth") { authRouter() } }

                val response = client.get("/auth/sign-in/microsoft?redirect_to=//evil.example")

                assertEquals(HttpStatusCode.Found, response.status)
                assertEquals("/auth/sign-in?redirect_to=%2F", response.headers["Location"])
                assertTrue(response.headers.getAll(HttpHeaders.SetCookie).orEmpty().none { "seam_oauth_state" in it })
            }
        }

    @Test
    fun `Starting a Microsoft sign-in when already signed in goes straight to redirect_to`() = withMicrosoftSignIn {
        // A stale tab's button should not send a signed-in player through Microsoft again.
        testApplication {
            val client = createClient { followRedirects = false }
            routing { route("/auth") { authRouter() } }

            val response = client.get("/auth/sign-in/microsoft?redirect_to=/worlds/4") {
                cookie(AUTH_COOKIE, CreateTokenStep.process(user).getOrNull()!!)
            }

            assertEquals(HttpStatusCode.Found, response.status)
            assertEquals("/worlds/4", response.headers["Location"])
            assertTrue(response.headers.getAll(HttpHeaders.SetCookie).orEmpty().none { "seam_oauth_state" in it })
        }
    }

    @Test
    fun `Redirects to sign-out when an error occurs`() = testApplication {
        val client = createClient { followRedirects = false }

        routing {
            route("/auth") {
                authRouter()
            }
        }

        val response = client.get("/auth/sign-in") {
            cookie(AUTH_COOKIE, "invalidtoken")
        }

        assertEquals(HttpStatusCode.Found, response.status)
        assertEquals("/auth/sign-out?error=invalid_token", response.headers["Location"])
    }
}