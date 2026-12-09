package app.mcorg.presentation.handler.auth

import app.mcorg.config.CacheManager
import app.mcorg.domain.model.user.MinecraftProfile
import app.mcorg.domain.model.user.TokenProfile
import app.mcorg.pipeline.auth.commonsteps.CreateUserIfNotExistsStep
import app.mcorg.pipeline.auth.commonsteps.GlobalRoles
import app.mcorg.pipeline.auth.commonsteps.AUTH_TIME_CLAIM
import app.mcorg.pipeline.auth.commonsteps.CreateTokenStep
import app.mcorg.presentation.consts.AUTH_COOKIE
import app.mcorg.presentation.consts.ISSUER
import app.mcorg.presentation.plugins.AdminPlugin
import app.mcorg.presentation.plugins.AuthPlugin
import app.mcorg.presentation.plugins.BannedPlugin
import app.mcorg.presentation.plugins.UpdateActiveWorldPlugin
import app.mcorg.presentation.security.JwtHelper
import app.mcorg.presentation.security.SessionPolicy
import app.mcorg.presentation.security.algorithm
import app.mcorg.presentation.utils.getUser
import app.mcorg.test.WithUser
import app.mcorg.test.postgres.DatabaseTestExtension
import app.mcorg.test.postgres.withBrokenBanLookup
import com.auth0.jwt.JWT
import com.auth0.jwt.interfaces.DecodedJWT
import io.ktor.client.HttpClient
import io.ktor.client.request.cookie
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.Cookie
import io.ktor.http.HttpStatusCode
import io.ktor.http.setCookie
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.extension.ExtendWith
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Date
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * MCO-638: a session slides for an active player, up to the absolute cap, and its claims come from
 * the database rather than from the token it replaces.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
@Tag("database")
class SessionRefreshIT : WithUser() {

    private val now: Instant get() = Instant.now().truncatedTo(ChronoUnit.SECONDS)

    // ── Refresh ──────────────────────────────────────────────────────────

    @Test
    fun `a day-old session is re-minted with its sign-in time kept`() = testApplication {
        val client = setup()
        val authTime = now.minus(Duration.ofDays(3))

        val response = client.get("/page") { session(user, authTime, issuedAt = now.minus(Duration.ofHours(25))) }

        assertEquals(HttpStatusCode.OK, response.status)
        val cookie = assertNotNull(response.sessionCookie(), "a day-old token is replaced")
        val token = JWT.decode(cookie.value)
        assertEquals(authTime, token.authTime(), "the cap is counted from the original sign-in")
        assertTrue(Duration.between(token.issuedAtAsInstant, Instant.now()).abs() < Duration.ofMinutes(1), "iat is now")
        assertEquals(token.issuedAtAsInstant.plus(SessionPolicy.IDLE_TIMEOUT), token.expiresAtAsInstant)
        assertEquals(token.expiresAtAsInstant.epochSecond, cookie.expires!!.timestamp / 1000, "the cookie expires with the token")
    }

    @Test
    fun `a session minted less than a day ago is left alone`() = testApplication {
        val client = setup()

        val response = client.get("/page") { session(user, now.minus(Duration.ofDays(3)), issuedAt = now.minus(Duration.ofHours(23))) }

        assertEquals(HttpStatusCode.OK, response.status)
        assertNull(response.sessionCookie())
    }

    @Test
    fun `a refresh re-reads the username instead of copying the old claim`() = testApplication {
        val client = setup()
        val stale = user.copy(minecraftUsername = "OldName", displayName = "OldName")

        val response = client.get("/page") { session(stale, now.minus(Duration.ofDays(2)), issuedAt = now.minus(Duration.ofHours(25))) }

        val token = JWT.decode(assertNotNull(response.sessionCookie()).value)
        assertEquals(user.minecraftUsername, token.getClaim("minecraft_username").asString())
        assertEquals(user.minecraftUsername, token.getClaim("display_name").asString())
    }

    @Test
    fun `a refresh near the cap expires at the cap, not a week out`() = testApplication {
        val client = setup()
        val authTime = now.minus(Duration.ofDays(29)).minus(Duration.ofHours(12))

        val response = client.get("/page") { session(user, authTime, issuedAt = now.minus(Duration.ofHours(25))) }

        val token = JWT.decode(assertNotNull(response.sessionCookie()).value)
        assertEquals(authTime.plus(SessionPolicy.ABSOLUTE_CAP), token.expiresAtAsInstant)
    }

    @Test
    fun `a prefetch does not refresh the session`() = testApplication {
        val client = setup()

        val response = client.get("/page") {
            session(user, now.minus(Duration.ofDays(3)), issuedAt = now.minus(Duration.ofHours(25)))
            header("Sec-Purpose", "prefetch;prerender")
        }

        assertEquals(HttpStatusCode.OK, response.status)
        assertNull(response.sessionCookie(), "a prefetch has no side effects")
    }

    @Test
    fun `a token from before auth_time existed is not refreshed`() = testApplication {
        val client = setup()

        val response = client.get("/page") { cookie(AUTH_COOKIE, legacyToken(expiresAt = now.plus(Duration.ofHours(1)))) }

        assertEquals(HttpStatusCode.OK, response.status)
        assertNull(response.sessionCookie(), "it lives out its own expiry")
    }

    @Test
    fun `a world switch on a token from before auth_time does not start a new 30 days`() = testApplication {
        val client = setup()
        val expiresAt = now.plus(Duration.ofHours(1))

        val response = client.get("/worlds/42") { cookie(AUTH_COOKIE, legacyToken(expiresAt)) }

        val token = JWT.decode(assertNotNull(response.sessionCookie()).value)
        assertEquals(expiresAt.minus(Duration.ofHours(8)), token.authTime(), "counted from when the old token was minted")
        assertEquals(42, token.getClaim("active_world_id").asInt())
    }

    @Test
    fun `a banned player's day-old session is refused without a new cookie`() = testApplication {
        val client = setup()
        val banned = createExtraUser("banned")

        val response = client.get("/page") { session(banned, now.minus(Duration.ofDays(2)), issuedAt = now.minus(Duration.ofHours(25))) }

        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertNull(response.sessionCookie(), "the refusal does not extend the session")
    }

    @Test
    fun `no session is minted from roles that could not be read`() = testApplication {
        val client = setup()
        val player = createExtraUser("demo_user")

        val response = withBrokenBanLookup(player.id) {
            client.get("/page") { session(player, now.minus(Duration.ofDays(2)), issuedAt = now.minus(Duration.ofHours(25))) }
        }

        assertEquals(HttpStatusCode.ServiceUnavailable, response.status)
        assertNull(response.sessionCookie(), "a token with an empty roles claim would drop demo_user for a week")
    }

    // ── Idle timeout and absolute cap ────────────────────────────────────

    @Test
    fun `a session unused for longer than the idle timeout signs in again`() = testApplication {
        val client = setup()
        val issuedAt = now.minus(SessionPolicy.IDLE_TIMEOUT).minus(Duration.ofMinutes(1))

        val response = client.get("/page") { session(user, authTime = issuedAt, issuedAt = issuedAt) }

        assertSentToSignIn(response)
    }

    @Test
    fun `an active session past the absolute cap signs in again`() = testApplication {
        val client = setup()
        // Refreshed yesterday, so the idle window is open, but the sign-in was over 30 days ago:
        // that refresh minted the token to expire at the cap, which has now passed.
        val authTime = now.minus(SessionPolicy.ABSOLUTE_CAP).minus(Duration.ofHours(1))

        val response = client.get("/page") { session(user, authTime, issuedAt = now.minus(Duration.ofHours(23))) }

        assertSentToSignIn(response)
    }

    // ── Roles come from the database ─────────────────────────────────────

    @Test
    fun `a role revoked in the database is refused although the token still claims it`() = testApplication {
        val client = setup()
        val revoked = createExtraUser().copy(roles = listOf("superadmin"))

        val response = client.get("/admin") { session(revoked, now, issuedAt = now) }

        assertEquals(HttpStatusCode.NotFound, response.status)
    }

    @Test
    fun `a role granted in the database counts before the token carries it`() = testApplication {
        val client = setup()
        val granted = createExtraUser("superadmin").copy(roles = emptyList())

        val response = client.get("/admin") { session(granted, now, issuedAt = now) }

        assertEquals(HttpStatusCode.OK, response.status)
    }

    @Test
    fun `a refreshed token carries the database's roles, not the old claim`() = testApplication {
        val client = setup()
        val revoked = createExtraUser("idea_reviewer").copy(roles = listOf("superadmin", "idea_reviewer"))

        val response = client.get("/page") { session(revoked, now.minus(Duration.ofDays(2)), issuedAt = now.minus(Duration.ofHours(25))) }

        val token = JWT.decode(assertNotNull(response.sessionCookie()).value)
        assertEquals(listOf("idea_reviewer"), token.getClaim("roles").asList(String::class.java))
    }

    @Test
    fun `signing in again drops the cached roles`() {
        val player = createExtraUser()
        CacheManager.globalRoles.put(player.id, GlobalRoles(active = emptyList(), banned = false))

        runBlocking { CreateUserIfNotExistsStep.process(MinecraftProfile(player.uuid, player.minecraftUsername)) }

        assertNull(CacheManager.globalRoles.getIfPresent(player.id), "a role granted by hand counts from this sign-in")
    }

    // ── UpdateActiveWorldPlugin ──────────────────────────────────────────

    @Test
    fun `opening another world re-mints from the database with the sign-in time kept`() = testApplication {
        val client = setup()
        val authTime = now.minus(Duration.ofDays(2))
        val stale = user.copy(roles = listOf("superadmin"), activeWorldId = 1)

        val response = client.get("/worlds/42") { session(stale, authTime, issuedAt = now.minus(Duration.ofHours(1))) }

        assertEquals(HttpStatusCode.OK, response.status)
        val token = JWT.decode(assertNotNull(response.sessionCookie(), "the active world moved").value)
        assertEquals(42, token.getClaim("active_world_id").asInt())
        assertEquals(authTime, token.authTime(), "a world switch does not extend the cap")
        assertEquals(emptyList(), token.getClaim("roles").asList(String::class.java), "the revoked role is not copied forward")
    }

    @Test
    fun `opening the world the session already points at sets no cookie`() = testApplication {
        val client = setup()

        val response = client.get("/worlds/42") { session(user.copy(activeWorldId = 42), now, issuedAt = now) }

        assertEquals(HttpStatusCode.OK, response.status)
        assertNull(response.sessionCookie())
    }

    @Test
    fun `a prefetch of another world does not move the active world`() = testApplication {
        val client = setup()

        val response = client.get("/worlds/42") {
            session(user.copy(activeWorldId = 1), now, issuedAt = now)
            header("Sec-Purpose", "prefetch")
        }

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("world 1", response.bodyAsText(), "the handler still sees the session's own world")
        assertNull(response.sessionCookie(), "a prefetch has no side effects")
    }

    // ── Helpers ──────────────────────────────────────────────────────────

    private fun io.ktor.client.request.HttpRequestBuilder.session(profile: TokenProfile, authTime: Instant, issuedAt: Instant) {
        cookie(AUTH_COOKIE, CreateTokenStep.mint(profile, authTime, issuedAt).getOrNull()!!.token)
    }

    /** What CreateTokenStep minted before MCO-638: no `iat`, no `auth_time`, `exp` 8 hours out. */
    private fun legacyToken(expiresAt: Instant): String = JWT.create()
        .withAudience(JwtHelper.AUDIENCE)
        .withIssuer(ISSUER)
        .withClaim("sub", user.id)
        .withClaim("minecraft_username", user.minecraftUsername)
        .withClaim("minecraft_uuid", user.uuid)
        .withClaim("display_name", user.displayName)
        .withClaim("roles", user.roles)
        .withExpiresAt(Date.from(expiresAt))
        .sign(JwtHelper.algorithm())

    private fun HttpResponse.sessionCookie(): Cookie? = setCookie().find { it.name == AUTH_COOKIE && it.value.isNotEmpty() }

    private fun DecodedJWT.authTime(): Instant = getClaim(AUTH_TIME_CLAIM).asDate().toInstant()

    private fun assertSentToSignIn(response: HttpResponse) {
        assertEquals(HttpStatusCode.Found, response.status)
        assertTrue(response.headers["Location"]!!.startsWith("/auth/sign-out"), "was: ${response.headers["Location"]}")
        assertEquals("", response.setCookie().find { it.name == AUTH_COOKIE }?.value, "the expired token is cleared")
    }

    private fun ApplicationTestBuilder.setup(): HttpClient {
        routing {
            install(AuthPlugin)
            route("") {
                install(BannedPlugin)
                get("/page") { call.respondText("page") }
                route("/admin") {
                    install(AdminPlugin)
                    get { call.respondText("admin") }
                }
                route("/worlds/{worldId}") {
                    install(UpdateActiveWorldPlugin)
                    get { call.respondText("world ${call.getUser().activeWorldId}") }
                }
            }
        }
        return createClient { followRedirects = false }
    }
}
