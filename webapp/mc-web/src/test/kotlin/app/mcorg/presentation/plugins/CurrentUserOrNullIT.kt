package app.mcorg.presentation.plugins

import app.mcorg.presentation.consts.AUTH_COOKIE
import app.mcorg.presentation.consts.ISSUER
import app.mcorg.presentation.router.configureAppRouter
import app.mcorg.presentation.security.JwtHelper
import app.mcorg.presentation.security.getKeys
import app.mcorg.test.WithUser
import app.mcorg.test.postgres.DatabaseTestExtension
import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import io.ktor.client.HttpClient
import io.ktor.client.request.cookie
import io.ktor.client.request.get
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.extension.ExtendWith
import java.util.Date
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

/**
 * MCO-719: the status pages and /privacy show the signed-in header when they can, and a signed-out
 * one otherwise. They only read the cookie: a bad one must never redirect, set a cookie (a 404 that
 * signs you out is a loop) or leave a stack trace.
 */
@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class CurrentUserOrNullIT : WithUser() {

    private val drawer = "<dialog class=\"nav-drawer\""

    @Test
    fun `a valid cookie on a 404 renders the signed-in header and drawer, privately cacheable only`() = testApplication {
        val response = app().get("/worlds/not-a-world/roadmap") { addAuthCookie(this) }

        assertEquals(HttpStatusCode.NotFound, response.status)
        val body = response.bodyAsText()
        assertContains(body, drawer)
        assertContains(body, user.minecraftUsername)
        assertEquals("private", response.headers[HttpHeaders.CacheControl])
    }

    @Test
    fun `a valid cookie on privacy renders the signed-in header and drawer, privately cacheable only`() = testApplication {
        val response = app().get("/privacy") { addAuthCookie(this) }

        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        assertContains(body, drawer)
        assertContains(body, user.minecraftUsername)
        assertEquals("private", response.headers[HttpHeaders.CacheControl])
    }

    @Test
    fun `no cookie renders privacy signed out and publicly cacheable`() = testApplication {
        val response = app().get("/privacy")

        assertEquals(HttpStatusCode.OK, response.status)
        assertFalse(response.bodyAsText().contains(drawer))
        assertNull(response.headers[HttpHeaders.CacheControl])
    }

    @Test
    fun `a garbage, forged or expired cookie renders privacy signed out with no redirect and no Set-Cookie`() = testApplication {
        val client = app()
        val valid = validToken()
        val bad = listOf(
            "garbage",
            "a.b.c",
            "a.b.c.d",
            valid.dropLast(4) + "AAAA",
            expiredToken(),
        )

        bad.forEach { cookieValue ->
            val response = client.get("/privacy") { cookie(AUTH_COOKIE, cookieValue) }

            assertEquals(HttpStatusCode.OK, response.status, "cookie: $cookieValue")
            assertFalse(response.bodyAsText().contains(drawer), "cookie: $cookieValue")
            assertNull(response.headers[HttpHeaders.SetCookie], "cookie: $cookieValue")
            assertNull(response.headers[HttpHeaders.Location], "cookie: $cookieValue")
        }
    }

    private fun validToken(): String {
        val request = io.ktor.client.request.HttpRequestBuilder()
        addAuthCookie(request)
        return request.headers[HttpHeaders.Cookie]!!.substringAfter("$AUTH_COOKIE=")
    }

    private fun expiredToken(): String {
        val (publicKey, privateKey) = JwtHelper.getKeys()
        return JWT.create()
            .withAudience(JwtHelper.AUDIENCE)
            .withIssuer(ISSUER)
            .withClaim("sub", user.id)
            .withClaim("minecraft_username", user.minecraftUsername)
            .withClaim("minecraft_uuid", user.uuid)
            .withClaim("display_name", user.displayName)
            .withClaim("roles", emptyList<String>())
            .withExpiresAt(Date(System.currentTimeMillis() - 3_600_000))
            .sign(Algorithm.RSA256(publicKey, privateKey))
    }

    private fun ApplicationTestBuilder.app(): HttpClient = run {
        application {
            configureStatusStaticRouter()
            configureAppRouter()
        }
        createClient { followRedirects = false }
    }
}
