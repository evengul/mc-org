package app.mcorg.presentation.handler.auth

import app.mcorg.presentation.consts.AUTH_COOKIE
import app.mcorg.pipeline.auth.commonsteps.CreateTokenStep
import app.mcorg.presentation.plugins.AuthPlugin
import app.mcorg.presentation.plugins.configureMonitoring
import app.mcorg.presentation.security.SessionPolicy
import app.mcorg.test.WithUser
import app.mcorg.test.postgres.DatabaseTestExtension
import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.classic.spi.ThrowableProxyUtil
import ch.qos.logback.core.read.ListAppender
import com.auth0.jwt.JWT
import com.auth0.jwt.exceptions.JWTDecodeException
import io.ktor.client.HttpClient
import io.ktor.client.request.cookie
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.statement.bodyAsText
import io.ktor.http.setCookie
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.server.response.respond
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.extension.ExtendWith
import org.slf4j.LoggerFactory
import java.time.Duration
import java.time.Instant
import java.util.Base64
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
@Tag("database")
class AuthPluginIT : WithUser() {
    @Test
    fun `Should allow all static paths`() = testApplication {
        val client = setup()

        val response = client.get("/static/file.txt")
        assertEquals(HttpStatusCode.OK, response.status)
    }

    @Test
    fun `Should allow all asset paths`() = testApplication {
        val client = setup()

        val response = client.get("/assets/image.png")
        assertEquals(HttpStatusCode.OK, response.status)
    }

    @Test
    fun `Should allow favicon path`() = testApplication {
        val client = setup()

        val response = client.get("/favicon.ico")
        assertEquals(HttpStatusCode.OK, response.status)
    }

    @Test
    fun `Should send to sign out if token is invalid`() = testApplication {
        val client = setup()

        val response = client.get("/some-protected-path") {
            cookie(AUTH_COOKIE, "invalid-token")
        }
        assertEquals(HttpStatusCode.Found, response.status)
        assertEquals("/auth/sign-out?error=invalid_token", response.headers["Location"])
    }

    @Test
    fun `An HTMX request with an invalid token is redirected with HX-Redirect, not a 302`() = testApplication {
        val client = setup()

        val response = client.get("/some-protected-path") {
            cookie(AUTH_COOKIE, "invalid-token")
            header("HX-Request", "true")
        }
        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("/auth/sign-out?error=invalid_token", response.headers["HX-Redirect"])
        assertNull(response.headers["Location"])
        assertEquals("", response.bodyAsText())
    }

    @Test
    fun `An invalid token clears the cookie with or without HTMX`() = testApplication {
        val client = setup()

        listOf(false, true).forEach { htmx ->
            val response = client.get("/some-protected-path") {
                cookie(AUTH_COOKIE, "invalid-token")
                if (htmx) header("HX-Request", "true")
            }
            val cleared = response.setCookie().singleOrNull { it.name == AUTH_COOKIE }
            assertNotNull(cleared, "htmx=$htmx should clear the auth cookie")
            assertEquals("", cleared.value)
            assertEquals(0, cleared.maxAge)
        }
    }

    @Test
    fun `Should send to sign in if no token`() = testApplication {
        val client = setup()

        val response = client.get("/some-protected-path")
        assertEquals(HttpStatusCode.Found, response.status)
        assertEquals("/auth/sign-in?redirect_to=%2Fsome-protected-path", response.headers["Location"])
    }

    @Test
    fun `A plain request keeps its whole query string through sign-in`() = testApplication {
        val client = setup()

        val response = client.get("/some-protected-path?tab=tasks&drill=minecraft%3Adiamond")
        assertEquals(HttpStatusCode.Found, response.status)
        assertEquals("/some-protected-path?tab=tasks&drill=minecraft%3Adiamond", redirectTo(response.headers["Location"]))
    }

    @Test
    fun `An HTMX request with no token is sent to sign in, back to the page it was clicked on`() = testApplication {
        val client = setup()

        val response = client.post("/some-fragment-endpoint") {
            header("HX-Request", "true")
            header("HX-Current-URL", "http://localhost/worlds/3/projects/43?tab=tasks&drill=minecraft%3Adiamond")
        }
        assertEquals(HttpStatusCode.OK, response.status)
        assertNull(response.headers["Location"])
        assertEquals("/worlds/3/projects/43?tab=tasks&drill=minecraft%3Adiamond", redirectTo(response.headers["HX-Redirect"]))
    }

    @Test
    fun `An ampersand in the current page's path cannot add a parameter of its own`() = testApplication {
        val client = setup()

        val response = client.post("/some-fragment-endpoint") {
            header("HX-Request", "true")
            header("HX-Current-URL", "http://localhost/worlds/3/a&redirect_to=/elsewhere")
        }
        assertEquals("/worlds/3/a&redirect_to=/elsewhere", redirectTo(response.headers["HX-Redirect"]))
    }

    @Test
    fun `An HTMX request with no token and no usable current URL falls back to its own URI`() = testApplication {
        val client = setup()

        listOf(null, "not a url", "relative/path", "http://localhost").forEach { currentUrl ->
            val response = client.get("/some-protected-path?tab=tasks") {
                header("HX-Request", "true")
                if (currentUrl != null) header("HX-Current-URL", currentUrl)
            }
            assertEquals("/some-protected-path?tab=tasks", redirectTo(response.headers["HX-Redirect"]), "HX-Current-URL=$currentUrl")
        }
    }

    @Test
    fun `A plain request ignores HX-Current-URL`() = testApplication {
        val client = setup()

        val response = client.get("/some-protected-path") {
            header("HX-Current-URL", "http://localhost/worlds/3")
        }
        assertEquals(HttpStatusCode.Found, response.status)
        assertEquals("/some-protected-path", redirectTo(response.headers["Location"]))
    }

    /** The one `redirect_to` the sign-in page would read, decoded, or a failure if there are several. */
    private fun redirectTo(location: String?): String? {
        assertNotNull(location)
        val url = Url(location)
        assertEquals("/auth/sign-in", url.encodedPath)
        return url.parameters.getAll("redirect_to")?.single()
    }

    @Test
    fun `Should allow access to protected path with valid token`() = testApplication {
        val client = setup()

        val response = client.get("/some-protected-path") {
            addAuthCookie(this)
        }
        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("protected content", response.bodyAsText())
    }

    @Test
    fun `a token whose header or payload is not JSON leaves the decoded text out of the log`() = testApplication {
        // MCO-596. java-jwt's JWTParser builds "The string '%s' doesn't have a valid JSON format."
        // with the base64-decoded segment as %s, so a crafted cookie is text its sender chose. Anyone
        // can send one: AuthPlugin converts the cookie on every non-exempt request.
        val sentinel = "sender-chosen-text-596"
        val segment = { text: String -> Base64.getUrlEncoder().withoutPadding().encodeToString(text.toByteArray()) }
        val validHeader = segment("""{"alg":"RS256","typ":"JWT"}""")
        val tokens = listOf(
            "$validHeader.${segment("not json $sentinel")}.c2ln",
            "${segment("not json $sentinel")}.${segment("{}")}.c2ln",
        )
        tokens.forEach { token ->
            // The premise: java-jwt really does put the decoded text in its message. Without this
            // the absence check below would pass for the wrong reason.
            val message = assertFailsWith<JWTDecodeException> { JWT.decode(token) }.message.orEmpty()
            assertTrue(message.contains(sentinel), "java-jwt no longer echoes the segment; was: $message")
        }

        val root = LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME) as Logger
        val appender = ListAppender<ILoggingEvent>().also { it.start() }
        root.addAppender(appender)
        try {
            val client = setup()
            tokens.forEach { token ->
                val response = client.get("/some-protected-path") { cookie(AUTH_COOKIE, token) }
                assertEquals("/auth/sign-out?error=invalid_token", response.headers["Location"])
            }

            val rendered = appender.list.joinToString("\n") { event ->
                // Everything slf4j would print: the formatted message plus any attached throwable.
                event.formattedMessage + (event.throwableProxy?.let { "\n" + ThrowableProxyUtil.asString(it) } ?: "")
            }
            assertFalse(rendered.contains(sentinel), "the decoded token reached the log: $rendered")
            // A garbled cookie is the client's problem: nothing on the auth path above INFO. Scoped to
            // our own loggers so an unrelated library WARN cannot fail this.
            assertTrue(
                appender.list.none { it.loggerName.startsWith("app.mcorg") && it.level.isGreaterOrEqual(Level.WARN) },
                "logged: $rendered",
            )
        } finally {
            root.detachAppender(appender)
        }
    }

    @Test
    fun `the inbound line says why the session was let through or sent away`() = testApplication {
        // MCO-828. Production saw a second GET of a page, a few ms after the first, answered with
        // a 302 to /auth/sign-in and sql=0. These pin which verdict leads where: only a request
        // with no cookie at all goes to /auth/sign-in; a cookie that is there but expired or
        // refused goes to /auth/sign-out with its reason.
        val root = LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME) as Logger
        val appender = ListAppender<ILoggingEvent>().also { it.start() }
        val rootLevel = root.level
        root.level = Level.INFO
        root.addAppender(appender)
        try {
            application { configureMonitoring() }
            val client = setup()
            val expiredAt = Instant.now().minus(SessionPolicy.IDLE_TIMEOUT).minus(Duration.ofMinutes(1))
            val expired = CreateTokenStep.mint(user, expiredAt, expiredAt).getOrNull()!!.token

            val locations = listOf(
                client.get("/some-protected-path"),
                client.get("/some-protected-path") { cookie(AUTH_COOKIE, expired) },
                client.get("/some-protected-path") { cookie(AUTH_COOKIE, "not-a-jwt") },
                client.get("/some-protected-path") { addAuthCookie(this) },
                client.get("/static/file.txt"),
            ).map { it.headers["Location"] }

            assertEquals(
                listOf(
                    "/auth/sign-in?redirect_to=%2Fsome-protected-path",
                    "/auth/sign-out?error=expired_token",
                    "/auth/sign-out?error=invalid_token",
                    null,
                    null,
                ),
                locations,
            )
            val inbound = appender.list.map { it.formattedMessage }.filter { it.startsWith("inbound ") }
            assertEquals(
                listOf("none", "expired", "refused", "valid", "-"),
                inbound.map { Regex(" auth=(\\S+) ").find(it)?.groupValues?.get(1) },
                inbound.joinToString("\n"),
            )
            assertFalse(inbound.any { expired in it }, "the token reached the log")
        } finally {
            root.detachAppender(appender)
            root.level = rootLevel
        }
    }

    private fun ApplicationTestBuilder.setup(): HttpClient {
        routing {
            install(AuthPlugin)
            get("/static/file.txt") {
                call.respond(HttpStatusCode.OK)
            }
            get("/assets/image.png") {
                call.respond(HttpStatusCode.OK)
            }
            get("/favicon.ico") {
                call.respond(HttpStatusCode.OK)
            }
            get("/some-protected-path") {
                call.respond(HttpStatusCode.OK, "protected content")
            }
            post("/some-fragment-endpoint") {
                call.respond(HttpStatusCode.OK, "fragment")
            }
        }

        return createClient { followRedirects = false }
    }
}