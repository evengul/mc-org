package app.mcorg.presentation.plugins

import app.mcorg.presentation.router.configureAppRouter
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.install
import io.ktor.server.application.plugin
import io.ktor.server.application.createRouteScopedPlugin
import io.ktor.server.response.respondText
import io.ktor.server.routing.RoutingNode
import io.ktor.server.routing.RoutingRoot
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import kotlin.test.assertEquals
import org.junit.jupiter.api.Test

/**
 * Which routes someone who is not signed in may read (MCO-691). Pinned as a set, so opening another
 * one is a change to this test and a decision someone made, never a side effect of a refactor.
 */
class ReadableSignedOutRoutesTest {

    @Test
    fun `the design catalog and a design are the only routes readable signed out`() = testApplication {
        lateinit var root: RoutingNode
        application {
            configureAppRouter()
            root = plugin(RoutingRoot)
        }
        startApplication()

        assertEquals(
            setOf(
                "/(rate limit DESIGN_READ_SIGNED_OUT)/designs/(method:GET)",
                "/(rate limit DESIGN_READ_SIGNED_OUT)/designs/{ideaId}/(method:GET)",
            ),
            readableSignedOutRoutes(root),
        )
    }

    /**
     * Why the marker is read by the root plugin, and what it does not reach: the routes nested under
     * a marked GET, a POST to the same address, and a GET beside it all keep the redirect. And a
     * plugin between the root and the marked route already sees whatever AuthPlugin decided.
     */
    @Test
    fun `the marker opens one GET, runs before the plugins under the root, and is not inherited`() = testApplication {
        val seen = mutableListOf<String>()
        val between = createRouteScopedPlugin("Between") {
            onUnansweredCall { call -> seen += "between ran on ${call.parameters["id"]}" }
        }
        routing {
            install(AuthPlugin)
            route("/things/{id}") {
                install(between)
                readableSignedOut { call.respondText("read") }
                post { call.respondText("written") }
                get("/more") { call.respondText("more") }
            }
        }
        val client = createClient { followRedirects = false }

        assertEquals(HttpStatusCode.OK, client.get("/things/1").status)
        assertEquals("read", client.get("/things/1").bodyAsText())
        assertEquals(HttpStatusCode.Found, client.post("/things/1").status)
        assertEquals(HttpStatusCode.Found, client.get("/things/1/more").status)
        // Refused before the plugin between ever ran: AuthPlugin is first.
        assertEquals(listOf("between ran on 1", "between ran on 1"), seen)
    }
}
