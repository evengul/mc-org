package app.mcorg.presentation.handler.auth

import app.mcorg.config.AppConfig
import app.mcorg.domain.Production
import app.mcorg.presentation.consts.AUTH_COOKIE
import app.mcorg.presentation.router.authRouter
import app.mcorg.presentation.security.OAUTH_STATE_COOKIE
import app.mcorg.test.postgres.DatabaseTestExtension
import com.github.tomakehurst.wiremock.client.WireMock
import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo
import com.github.tomakehurst.wiremock.junit5.WireMockTest
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.cookie
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.setCookie
import io.ktor.server.routing.route
import io.ktor.server.testing.testApplication
import app.mcorg.config.Database
import app.mcorg.config.DatabaseConnectionProvider
import app.mcorg.pipeline.auth.SignInDatabaseWarmUp
import kotlinx.coroutines.Dispatchers
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.extension.ExtendWith
import java.net.URLEncoder
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLTransientConnectionException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@WireMockTest
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
@Tag("database")
class MicrosoftSignInIT {

    private lateinit var wireMock: WireMock

    @BeforeEach
    fun setup(wiremock: WireMockRuntimeInfo) {
        wireMock = wiremock.wireMock

        AppConfig.env = Production
        AppConfig.appHost = "app.seam.gg"
        AppConfig.skipMicrosoftSignIn = false

        AppConfig.microsoftLoginBaseUrl = wiremock.httpBaseUrl
        AppConfig.xboxAuthBaseUrl = wiremock.httpBaseUrl
        AppConfig.xstsAuthBaseUrl = wiremock.httpBaseUrl
        AppConfig.minecraftBaseUrl = wiremock.httpBaseUrl

        // The warm-up runs before the callback continues, so a connection count read after the
        // response is not a race (MCO-771).
        SignInDatabaseWarmUp.dispatcher = Dispatchers.Unconfined
    }

    @AfterEach
    fun restore() {
        SignInDatabaseWarmUp.dispatcher = Dispatchers.IO
        DatabaseTestExtension.installProvider()
    }

    /** Connections opened since [countConnections]; [failFirst] makes the first one throw. */
    private val connectionsOpened = AtomicInteger()

    private fun countConnections(failFirst: Boolean = false) {
        connectionsOpened.set(0)
        Database.setProvider(object : DatabaseConnectionProvider {
            override fun getConnection(): Connection {
                if (connectionsOpened.incrementAndGet() == 1 && failFirst) {
                    throw SQLTransientConnectionException("Pool - Connection is not available")
                }
                return DriverManager.getConnection(
                    DatabaseTestExtension.getJdbcUrl(),
                    DatabaseTestExtension.getUsername(),
                    DatabaseTestExtension.getPassword(),
                )
            }

            override fun close() = Unit
        })
    }

    @Test
    fun `Redirect to landing page with cookie when signed in successfully`() = testApplication {
        val client = createClient { followRedirects = false }

        val microsoftCode = "code123"

        routing {
            route("/auth") {
                authRouter()
            }
        }

        stubMicrosoftTokenEndpoint()
        stubXboxAuthEndpoint()
        stubXstsAuthEndpoint()
        stubMinecraftTokenEndpoint()
        stubMinecraftProfileEndpoint()

        val response = client.get("/auth/oidc/microsoft-complete?code=$microsoftCode&state=${state("/")}") {
            withNonceCookie(this)
        }

        assertEquals(HttpStatusCode.Found, response.status)
        assertEquals("/", response.headers["Location"])
        val cookie = response.setCookie().find { it.name == AUTH_COOKIE }
        assertNotNull(cookie)
        assert(cookie.value.isNotEmpty()) { "Auth cookie should not be empty" }
    }

    @Test
    fun `Redirect to custom URL when sign in with redirect URL`() = testApplication {
        val client = createClient { followRedirects = false }

        val microsoftCode = "code123"

        routing {
            route("/auth") {
                authRouter()
            }
        }

        stubMicrosoftTokenEndpoint()
        stubXboxAuthEndpoint()
        stubXstsAuthEndpoint()
        stubMinecraftTokenEndpoint()
        stubMinecraftProfileEndpoint()

        val response = client.get("/auth/oidc/microsoft-complete?code=$microsoftCode&state=${state("/custom-path")}") {
            withNonceCookie(this)
        }

        assertEquals(HttpStatusCode.Found, response.status)
        assertEquals("/custom-path", response.headers["Location"])
    }

    @Test
    fun `Should redirect to sign-out on error`() = testApplication {
        val client = createClient { followRedirects = false }

        routing {
            route("/auth") {
                authRouter()
            }
        }

        // Carries a valid nonce so the callback gets past the MCO-355 state check and reaches the
        // missing-code branch this test is actually about.
        val response = client.get("/auth/oidc/microsoft-complete?state=${state("/")}") {
            withNonceCookie(this)
        }

        assertEquals(HttpStatusCode.Found, response.status)
        assertEquals("/auth/sign-out?error=missing_code", response.headers["Location"])
    }

    // --- MCO-355: login CSRF -----------------------------------------------------------------

    @Test
    fun `a callback with no state nonce is rejected before the code is exchanged`() = testApplication {
        val client = createClient { followRedirects = false }

        routing { route("/auth") { authRouter() } }

        stubMicrosoftTokenEndpoint()
        countConnections()

        // The login-CSRF shape: the attacker sends the victim a callback URL carrying the
        // attacker's own authorization code. They cannot set a cookie on the victim's browser for
        // this origin, so the nonce half is missing.
        val response = client.get("/auth/oidc/microsoft-complete?code=attacker-code&state=/")

        assertEquals(HttpStatusCode.Found, response.status)
        assertEquals("/auth/sign-in?error=invalid_state", response.headers["Location"])
        assertNull(
            response.setCookie().find { it.name == AUTH_COOKIE },
            "a rejected callback must not issue a session cookie",
        )
        // Rejected *before* the exchange — the whole point, since the code is single-use.
        wireMock.verifyThat(0, WireMock.postRequestedFor(WireMock.urlEqualTo("/consumers/oauth2/v2.0/token")))
        // Nor does it wake the database (MCO-771).
        assertEquals(0, connectionsOpened.get(), "a forged callback must not open a connection")
    }

    @Test
    fun `a callback whose nonce does not match the cookie is rejected`() = testApplication {
        val client = createClient { followRedirects = false }

        routing { route("/auth") { authRouter() } }

        stubMicrosoftTokenEndpoint()
        countConnections()

        val response = client.get("/auth/oidc/microsoft-complete?code=attacker-code&state=someone-elses-nonce:/") {
            withNonceCookie(this)
        }

        assertEquals(HttpStatusCode.Found, response.status)
        assertEquals("/auth/sign-in?error=invalid_state", response.headers["Location"])
        wireMock.verifyThat(0, WireMock.postRequestedFor(WireMock.urlEqualTo("/consumers/oauth2/v2.0/token")))
        assertEquals(0, connectionsOpened.get(), "a nonce-mismatched callback must not open a connection")
    }

    // --- MCO-771: the database wakes while the upstream chain runs -------------------------------

    @Test
    fun `a genuine callback opens a connection before the upstream chain, even when it then fails`() = testApplication {
        // The positive control for the two zero counts above: Microsoft refuses the code, so the
        // chain stops before any step reaches the database, and the one connection is the warm-up.
        val client = createClient { followRedirects = false }
        routing { route("/auth") { authRouter() } }
        wireMock.register(WireMock.post("/consumers/oauth2/v2.0/token").willReturn(WireMock.aResponse().withStatus(400)))
        countConnections()

        val response = client.get("/auth/oidc/microsoft-complete?code=code123&state=${state("/")}") {
            withNonceCookie(this)
        }

        assertEquals(HttpStatusCode.Found, response.status)
        assertNull(response.setCookie().find { it.name == AUTH_COOKIE })
        assertEquals(1, connectionsOpened.get(), "the warm-up should have opened exactly one connection")
    }

    @Test
    fun `a failed warm-up does not change the sign-in`() = testApplication {
        val client = createClient { followRedirects = false }
        routing { route("/auth") { authRouter() } }
        stubMicrosoftTokenEndpoint()
        stubXboxAuthEndpoint()
        stubXstsAuthEndpoint()
        stubMinecraftTokenEndpoint()
        stubMinecraftProfileEndpoint()
        // The first checkout is the warm-up's, since it runs before the chain does.
        countConnections(failFirst = true)

        val response = client.get("/auth/oidc/microsoft-complete?code=code123&state=${state("/worlds/4")}") {
            withNonceCookie(this)
        }

        assertEquals(HttpStatusCode.Found, response.status)
        assertEquals("/worlds/4", response.headers["Location"])
        assertNotNull(response.setCookie().find { it.name == AUTH_COOKIE && it.value.isNotEmpty() })
        assertTrue(connectionsOpened.get() > 1, "the sign-in's own steps should have opened connections after the failed one")
    }

    @Test
    fun `a malformed percent-escape in state is rejected, not thrown`() = testApplication {
        // This handler is reachable without a session — AuthPlugin exempts /oidc so the callback
        // can arrive before one exists — which makes every parse on this path internet-facing.
        //
        // `parameters` is already percent-decoded by Ktor, and a second URLDecoder.decode() pass
        // used to run before the nonce check and outside any try/catch. URLDecoder throws
        // IllegalArgumentException on a stray `%`, so `state=%25zz` — which decodes to the literal
        // `%zz` — produced a 500 and a stack trace from an unauthenticated GET anyone could put in
        // a loop.
        val client = createClient { followRedirects = false }

        routing { route("/auth") { authRouter() } }
        stubMicrosoftTokenEndpoint()

        listOf("%25zz", "%25", "abc%252").forEach { hostileState ->
            val response = client.get("/auth/oidc/microsoft-complete?code=attacker-code&state=$hostileState")

            assertEquals(
                HttpStatusCode.Found, response.status,
                "state=$hostileState should be refused cleanly, not thrown on",
            )
            assertEquals("/auth/sign-in?error=invalid_state", response.headers["Location"])
        }

        // Still refused before the single-use code is spent.
        wireMock.verifyThat(0, WireMock.postRequestedFor(WireMock.urlEqualTo("/consumers/oauth2/v2.0/token")))
    }

    // --- MCO-437: the nonce is minted on click, not on render ------------------------------------

    @Test
    fun `the sign-in page sets no nonce cookie, and its button starts the sign-in`() = testApplication {
        // Rendering used to mint the nonce. The cookie holds one value, so any later render — a
        // second tab, a prefetch, an HTMX request AuthPlugin bounced here — replaced it, and the
        // sign-in already under way at Microsoft came back to `invalid_state`.
        val client = createClient { followRedirects = false }

        routing { route("/auth") { authRouter() } }

        val response = client.get("/auth/sign-in?redirect_to=/worlds/4")

        assertNull(
            response.setCookie().find { it.name == OAUTH_STATE_COOKIE },
            "rendering the sign-in page must not touch the nonce cookie",
        )
        val body = response.bodyAsText()
        assertTrue(
            body.contains("href=\"/auth/sign-in/microsoft?redirect_to=%2Fworlds%2F4\""),
            "the button should go through the start route, carrying redirect_to",
        )
        assertFalse(body.contains("oauth2/v2.0/authorize"), "the page should not link to Microsoft itself")
    }

    @Test
    fun `starting a sign-in issues a nonce cookie and sends its twin to Microsoft in state`() = testApplication {
        val client = createClient { followRedirects = false }

        routing { route("/auth") { authRouter() } }

        val response = client.get("/auth/sign-in/microsoft?redirect_to=/worlds/4")

        assertEquals(HttpStatusCode.Found, response.status)
        val nonceCookie = response.setCookie().find { it.name == OAUTH_STATE_COOKIE }
        assertNotNull(nonceCookie, "starting a sign-in should issue the nonce cookie")
        assertTrue(nonceCookie.value.isNotBlank(), "the nonce should not be empty")
        assertTrue(nonceCookie.httpOnly, "the nonce cookie must not be readable from JavaScript")

        val location = Url(assertNotNull(response.headers["Location"]))
        assertEquals("/consumers/oauth2/v2.0/authorize", location.encodedPath)
        // The same value has to reach Microsoft in `state`, or the callback can never match it.
        assertEquals("${nonceCookie.value}:/worlds/4", location.parameters["state"])
    }

    @Test
    fun `a prefetch of the start route mints no nonce, and nothing caches the redirect`() = testApplication {
        // Code review of MCO-437: a speculative load of the button's target — hover preloading,
        // a link preview — would otherwise replace the cookie of a sign-in under way in another tab.
        val client = createClient { followRedirects = false }

        routing { route("/auth") { authRouter() } }

        listOf("Sec-Purpose" to "prefetch", "Sec-Purpose" to "prefetch;prerender", "Purpose" to "prefetch").forEach { (name, value) ->
            val prefetch = client.get("/auth/sign-in/microsoft") { header(name, value) }
            assertEquals(HttpStatusCode.NoContent, prefetch.status, "$name: $value")
            assertNull(prefetch.setCookie().find { it.name == OAUTH_STATE_COOKIE }, "$name: $value")
            assertEquals("no-store", prefetch.headers[HttpHeaders.CacheControl], "$name: $value")
        }

        // The real click's redirect carries a one-off nonce, so it must not be cached either.
        val click = client.get("/auth/sign-in/microsoft")
        assertEquals("no-store", click.headers[HttpHeaders.CacheControl])
    }

    @Test
    fun `starting a sign-in refuses an off-site redirect_to`() = testApplication {
        val client = createClient { followRedirects = false }

        routing { route("/auth") { authRouter() } }

        val response = client.get("/auth/sign-in/microsoft?redirect_to=//evil.example")

        val state = Url(assertNotNull(response.headers["Location"])).parameters["state"]
        assertEquals("/", assertNotNull(state).substringAfter(':'))
    }

    @Test
    fun `rendering the sign-in page again mid-flight does not break the sign-in`() = testApplication {
        // The MCO-437 scenario end to end: start in one tab, render the page in another, finish
        // the first. The browser is modelled by hand so every cookie it would hold is explicit.
        val client = createClient { followRedirects = false }

        routing { route("/auth") { authRouter() } }

        stubMicrosoftTokenEndpoint()
        stubXboxAuthEndpoint()
        stubXstsAuthEndpoint()
        stubMinecraftTokenEndpoint()
        stubMinecraftProfileEndpoint()

        val start = client.get("/auth/sign-in/microsoft?redirect_to=/worlds/4")
        val nonce = assertNotNull(start.setCookie().find { it.name == OAUTH_STATE_COOKIE }).value
        val state = assertNotNull(Url(assertNotNull(start.headers["Location"])).parameters["state"])

        val secondRender = client.get("/auth/sign-in") { cookie(OAUTH_STATE_COOKIE, nonce) }
        val cookieNow = secondRender.setCookie().find { it.name == OAUTH_STATE_COOKIE }?.value ?: nonce

        val callback = client.get(
            "/auth/oidc/microsoft-complete?code=code123&state=${URLEncoder.encode(state, "UTF-8")}",
        ) { cookie(OAUTH_STATE_COOKIE, cookieNow) }

        assertEquals(HttpStatusCode.Found, callback.status)
        assertEquals("/worlds/4", callback.headers["Location"])
        assertNotNull(callback.setCookie().find { it.name == AUTH_COOKIE && it.value.isNotEmpty() })
    }

    // --- MCO-772: "Signing you in…" on the redirect URI, the chain one hop later ------------------

    /** The chain URL the pass-through page forwards to, read from the attribute the script reads. */
    private fun forwardTarget(body: String): String {
        val raw = assertNotNull(Regex("""data-sign-in-forward="([^"]*)"""").find(body), "no forward on the page").groupValues[1]
        return raw.replace("&amp;", "&")
    }

    @Test
    fun `the redirect URI answers with the signing-in page, spending nothing`() = testApplication {
        val client = createClient { followRedirects = false }
        routing { route("/auth") { authRouter() } }
        stubMicrosoftTokenEndpoint()
        countConnections()

        val response = client.get("/auth/oidc/microsoft-redirect?code=code123&state=${state("/worlds/4")}&session_state=s1") {
            withNonceCookie(this)
        }

        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        assertTrue("Signing you in" in body)
        assertEquals("no-store", response.headers[HttpHeaders.CacheControl])

        val target = Url(forwardTarget(body))
        assertEquals("/auth/oidc/microsoft-complete", target.encodedPath)
        assertEquals("code123", target.parameters["code"])
        assertEquals("$testNonce:/worlds/4", target.parameters["state"])
        assertNull(target.parameters["session_state"], "only what the chain reads is forwarded")
        // The fallback without script goes to the same place.
        assertTrue("""http-equiv="refresh"""" in body && "0;url=/auth/oidc/microsoft-complete?" in body)

        // Nothing spent: the code is not exchanged, the database is not woken, and the nonce the
        // chain needs is still in the browser.
        wireMock.verifyThat(0, WireMock.postRequestedFor(WireMock.urlEqualTo("/consumers/oauth2/v2.0/token")))
        assertEquals(0, connectionsOpened.get(), "the pass-through page must not open a connection")
        assertNull(response.setCookie().find { it.name == OAUTH_STATE_COOKIE }, "the page must not touch the nonce")
    }

    @Test
    fun `following the forward signs in, and a second forward is refused before the code is spent`() = testApplication {
        val client = createClient { followRedirects = false }
        routing { route("/auth") { authRouter() } }
        stubMicrosoftTokenEndpoint()
        stubXboxAuthEndpoint()
        stubXstsAuthEndpoint()
        stubMinecraftTokenEndpoint()
        stubMinecraftProfileEndpoint()

        val page = client.get("/auth/oidc/microsoft-redirect?code=code123&state=${state("/worlds/4")}") { withNonceCookie(this) }
        val target = forwardTarget(page.bodyAsText())

        val signedIn = client.get(target) { withNonceCookie(this) }
        assertEquals(HttpStatusCode.Found, signedIn.status)
        assertEquals("/worlds/4", signedIn.headers["Location"])
        assertNotNull(signedIn.setCookie().find { it.name == AUTH_COOKIE && it.value.isNotEmpty() })
        val nonceAfter = assertNotNull(signedIn.setCookie().find { it.name == OAUTH_STATE_COOKIE })
        assertEquals("", nonceAfter.value, "the chain clears the nonce, which is what refuses a second forward")

        // A reload of the page, then the forward again, from a browser that no longer has the nonce.
        val reloaded = client.get("/auth/oidc/microsoft-redirect?code=code123&state=${state("/worlds/4")}")
        assertEquals(HttpStatusCode.OK, reloaded.status)
        val again = client.get(forwardTarget(reloaded.bodyAsText()))
        assertEquals(HttpStatusCode.Found, again.status)
        assertEquals("/auth/sign-in?error=invalid_state", again.headers["Location"])
        assertNull(again.setCookie().find { it.name == AUTH_COOKIE && it.value.isNotEmpty() })

        wireMock.verifyThat(1, WireMock.postRequestedFor(WireMock.urlEqualTo("/consumers/oauth2/v2.0/token")))
    }

    @Test
    fun `a callback without a code goes straight to the chain, which answers as before`() = testApplication {
        val client = createClient { followRedirects = false }
        routing { route("/auth") { authRouter() } }

        val response = client.get(
            "/auth/oidc/microsoft-redirect?error=access_denied&error_description=typed+by+anyone&state=${state("/")}",
        ) { withNonceCookie(this) }

        assertEquals(HttpStatusCode.Found, response.status)
        val target = Url(assertNotNull(response.headers["Location"]))
        assertEquals("/auth/oidc/microsoft-complete", target.encodedPath)
        assertNull(target.parameters["error_description"])

        val denied = client.get(assertNotNull(response.headers["Location"])) { withNonceCookie(this) }
        assertEquals(HttpStatusCode.Found, denied.status)
        assertEquals(app.mcorg.pipeline.failure.SignOutReason.MICROSOFT_DENIED.url, denied.headers["Location"])
    }

    @Test
    fun `the pass-through page escapes what it carries`() = testApplication {
        val client = createClient { followRedirects = false }
        routing { route("/auth") { authRouter() } }

        val hostile = URLEncoder.encode("\"><script>alert(1)</script>", "UTF-8")
        val body = client.get("/auth/oidc/microsoft-redirect?code=$hostile&state=$hostile").bodyAsText()

        assertFalse("<script>alert(1)" in body, "the code must reach the page only encoded, in an attribute")
        assertEquals("\"><script>alert(1)</script>", Url(forwardTarget(body)).parameters["code"])
    }

    /** A fixed nonce for tests, paired with [withNonceCookie]. */
    private val testNonce = "test-nonce-value"

    private fun state(redirectPath: String) =
        URLEncoder.encode("$testNonce:$redirectPath", "UTF-8")

    private fun withNonceCookie(builder: HttpRequestBuilder) {
        builder.cookie(OAUTH_STATE_COOKIE, testNonce)
    }

    fun stubMicrosoftTokenEndpoint() {
        wireMock.register(WireMock.post("/consumers/oauth2/v2.0/token").willReturn(WireMock.aResponse().withStatus(200)
            // language=json
            .withBody("""
                {
                  "token_type": "Bearer",
                  "scope": "XboxLive.signin",
                  "expires_in": 3600,
                  "ext_expires_in": 3600,
                  "access_token": "EwB4A8l6BAAUo...",
                  "id_token": "..."
                }
            """.trimIndent())))
    }

    fun stubXboxAuthEndpoint() {
        wireMock.register(WireMock.post("/user/authenticate").willReturn(WireMock.aResponse().withBody(
            // language=json
            """
                {
                  "IssueInstant": "2024-10-01T12:34:56.789Z",
                  "NotAfter": "2024-10-01T13:34:56.789Z",
                  "Token": "xbox_token",
                  "DisplayClaims": {
                    "xui": [
                      {
                        "uhs": "1234567890abcdef"
                      }
                    ]
                  }
                }
            """.trimIndent()
        )))
    }

    fun stubXstsAuthEndpoint() {
        wireMock.register(WireMock.post("/xsts/authorize").willReturn(WireMock.aResponse().withBody(
            // language=json
            """
                {
                  "IssueInstant": "2024-10-01T12:34:56.789Z",
                  "NotAfter": "2024-10-01T13:34:56.789Z",
                  "Token": "xsts_token",
                  "DisplayClaims": {
                    "xui": [
                      {
                        "uhs": "1234567890abcdef"
                      }
                    ]
                  }
                }
            """.trimIndent()
        )))
    }

    fun stubMinecraftTokenEndpoint() {
        wireMock.register(WireMock.post("/authentication/login_with_xbox").willReturn(WireMock.aResponse().withBody(
            // language=json
            """
                {
                  "username": "evegul",
                  "roles": [],
                  "metadata": {},
                  "access_token": "minecraft_token",
                  "expires_in": 86400,
                  "token_type": "Bearer"
                }
            """.trimIndent()
        )))
    }

    fun stubMinecraftProfileEndpoint(
        // language=json
        body: String = """
                {
                  "id": "evegul-uuid",
                  "name": "evegul",
                  "skins": [],
                  "capes": []
                }
            """.trimIndent()
    ) {
        wireMock.register(WireMock.get("/minecraft/profile").willReturn(WireMock.aResponse().withBody(body)))
    }

    // --- MCO-722: the skin URL recorded for the player's head --------------------------------

    /** Signs in against a profile response of [profileBody] and returns the response status. */
    private fun signInWithProfile(profileBody: String): HttpStatusCode {
        var status = HttpStatusCode.InternalServerError
        testApplication {
            val client = createClient { followRedirects = false }
            routing { route("/auth") { authRouter() } }
            stubMicrosoftTokenEndpoint()
            stubXboxAuthEndpoint()
            stubXstsAuthEndpoint()
            stubMinecraftTokenEndpoint()
            stubMinecraftProfileEndpoint(profileBody)
            val response = client.get("/auth/oidc/microsoft-complete?code=c&state=${state("/")}") { withNonceCookie(this) }
            assertEquals("/", response.headers["Location"])
            status = response.status
        }
        return status
    }

    private fun recordedSkin() = (kotlinx.coroutines.runBlocking {
        app.mcorg.pipeline.head.ReadHeadStep.process("evegul-uuid")
    } as app.mcorg.pipeline.Result.Success).value?.skinUrl

    private fun profileWithSkins(skins: String) = """{"id":"evegul-uuid","name":"evegul","skins":$skins,"capes":[]}"""

    @Test
    fun `the active skin url from the profile is recorded at sign-in`() {
        val status = signInWithProfile(
            profileWithSkins(
                """[{"id":"1","state":"INACTIVE","url":"http://textures.minecraft.net/texture/old","variant":"CLASSIC"},
                    {"id":"2","state":"ACTIVE","url":"http://textures.minecraft.net/texture/new","variant":"SLIM"}]"""
            )
        )
        assertEquals(HttpStatusCode.Found, status)
        assertEquals("http://textures.minecraft.net/texture/new", recordedSkin())
    }

    @Test
    fun `signing in again with a new skin replaces the recorded url, and with none removes it`() {
        signInWithProfile(profileWithSkins("""[{"state":"ACTIVE","url":"http://textures.minecraft.net/texture/one"}]"""))
        signInWithProfile(profileWithSkins("""[{"state":"ACTIVE","url":"http://textures.minecraft.net/texture/two"}]"""))
        assertEquals("http://textures.minecraft.net/texture/two", recordedSkin())

        assertEquals(HttpStatusCode.Found, signInWithProfile(profileWithSkins("[]")))
        assertNull(recordedSkin())
    }

    @Test
    fun `a profile with no usable skin still signs in`() {
        for (skins in listOf("[]", "null", """[{"state":"ACTIVE"}]""", """[{"state":"ACTIVE","url":""}]""", """[{"state":"INACTIVE","url":"http://textures.minecraft.net/texture/x"}]""")) {
            assertEquals(HttpStatusCode.Found, signInWithProfile(profileWithSkins(skins)), skins)
            assertNull(recordedSkin(), skins)
        }
        // And one with no `skins` key at all.
        assertEquals(HttpStatusCode.Found, signInWithProfile("""{"id":"evegul-uuid","name":"evegul"}"""))
        assertNull(recordedSkin())
    }
}