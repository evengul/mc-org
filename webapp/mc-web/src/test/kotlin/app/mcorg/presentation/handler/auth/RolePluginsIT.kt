package app.mcorg.presentation.handler.auth

import app.mcorg.config.CacheManager
import app.mcorg.presentation.plugins.AdminPlugin
import app.mcorg.presentation.plugins.AuthPlugin
import app.mcorg.presentation.plugins.BannedPlugin
import app.mcorg.test.WithUser
import app.mcorg.test.postgres.DatabaseTestExtension
import app.mcorg.test.postgres.withBrokenBanLookup
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.extension.ExtendWith
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
@Tag("database")
class RolePluginsIT : WithUser() {

    @Test
    fun `A banned user should get 403 on protected routes`() = testApplication {
        val client = setup()

        val user = createExtraUser("banned")
        // Exercise the DB-lookup branch deterministically across test ordering.
        // Cache-hit branch has unit coverage in CacheManagerTest.
        CacheManager.globalRoles.invalidate(user.id)

        val response = client.get("/worlds") {
            addAuthCookie(this, user)
        }

        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertEquals("text/html;charset=utf-8", response.headers["Content-Type"])
        assertTrue(
            response.bodyAsText().contains("Account suspended"),
            "Banned response should render the bannedPage() HTML",
        )
    }

    @Test
    fun `A banned user's HTMX request gets the suspension as an alert, not the page`() = testApplication {
        val client = setup()

        val user = createExtraUser("banned")
        CacheManager.globalRoles.invalidate(user.id)

        val response = client.get("/worlds") {
            addAuthCookie(this, user)
            header("HX-Request", "true")
        }
        val body = response.bodyAsText()

        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertTrue(body.contains("hx-swap-oob=\"afterbegin:#alert-container\""), "should be the out-of-band alert; was: $body")
        assertTrue(body.contains("Account suspended"), body)
        assertFalse(body.contains("<html", ignoreCase = true), "a fragment, not the page; was: $body")
    }

    // MCO-275: the ban check fails closed. A lookup that cannot answer must not let the request
    // through, and must not tell the user they are suspended either — it is our error, not theirs.
    @Test
    fun `A ban lookup that fails refuses the request with 503, not as a ban`() = testApplication {
        val client = setup()
        val user = createExtraUser()
        val response = withBrokenBanLookup(user.id) {
            client.get("/worlds") { addAuthCookie(this, user) }
        }
        val body = response.bodyAsText()

        assertEquals(HttpStatusCode.ServiceUnavailable, response.status)
        assertFalse(body.contains("App content"), "the route must not run; was: $body")
        assertFalse(body.contains("Account suspended"), "a lookup error is not a ban; was: $body")
    }

    @Test
    fun `A ban lookup that fails under HTMX answers with the generic alert`() = testApplication {
        val client = setup()
        val user = createExtraUser()
        val response = withBrokenBanLookup(user.id) {
            client.get("/worlds") {
                addAuthCookie(this, user)
                header("HX-Request", "true")
            }
        }
        val body = response.bodyAsText()

        assertEquals(HttpStatusCode.ServiceUnavailable, response.status)
        assertTrue(body.contains("hx-swap-oob=\"afterbegin:#alert-container\""), "should be the out-of-band alert; was: $body")
        assertTrue(body.contains("generic-error"), body)
        assertFalse(body.contains("Account suspended"), body)
    }

    @Test
    fun `A non-banned user should access protected routes`() = testApplication {
        val client = setup()

        val user = createExtraUser()

        val response = client.get("/worlds") {
            addAuthCookie(this, user)
        }

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("App content", response.bodyAsText())
    }

    @Test
    fun `A user with no roles should not access adminRoutes`() = testApplication {
        val client = setup()

        val user = createExtraUser()

        val response = client.get("/admin") {
            addAuthCookie(this, user)
        }

        assertEquals(HttpStatusCode.NotFound, response.status)
    }

    @Test
    fun `An admin user should access adminRoutes`() = testApplication {
        val client = setup()

        val user = createExtraUser("superadmin")

        val response = client.get("/admin") {
            addAuthCookie(this, user)
        }

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("Admin content", response.bodyAsText())
    }

    // TODO: WorldAdmin role tests. Do when world routes tests are implemented.

    /**
     * MCO-356 — the control, not the status code.
     *
     * Every role plugin relies on `call.respond()` inside `onCall` suppressing the route handler.
     * Ktor's routing does guard on `call.isHandled`, so this is almost certainly fine — but every
     * existing test here asserts only the *status code*, and "almost certainly" is the wrong
     * confidence level for the thing that stops a non-owner deleting a world. A refusal that
     * returns 403 while still running the handler would pass all of them.
     *
     * So: a handler with an observable side effect, and an assertion that it did not happen.
     */
    @Test
    fun `a plugin refusal actually suppresses the handler, not just the response`() = testApplication {
        var handlerRan = false

        routing {
            install(AuthPlugin)
            route("/admin-side-effect") {
                install(AdminPlugin)
                get {
                    handlerRan = true
                    call.respondText("should never be reached")
                }
            }
        }
        val client = createClient { followRedirects = false }

        val response = client.get("/admin-side-effect") {
            addAuthCookie(this, createExtraUser())
        }

        assertEquals(HttpStatusCode.NotFound, response.status)
        assertFalse(handlerRan, "AdminPlugin returned 404 but the route handler still executed")
    }

    private fun ApplicationTestBuilder.setup(): HttpClient {
        routing {
            install(AuthPlugin)
            route("") {
                install(BannedPlugin)
                route("/worlds") {
                    get {
                        call.respondText("App content")
                    }
                }
                route("/admin") {
                    install(AdminPlugin)
                    get {
                        call.respondText("Admin content")
                    }
                }
            }
        }

        return createClient { followRedirects = false }
    }
}
