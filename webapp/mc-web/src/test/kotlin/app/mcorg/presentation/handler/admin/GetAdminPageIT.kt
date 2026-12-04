package app.mcorg.presentation.handler.admin

import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.world.CreateWorldInput
import app.mcorg.pipeline.world.CreateWorldStep
import app.mcorg.presentation.handler.AdminHandler
import app.mcorg.presentation.plugins.AuthPlugin
import app.mcorg.test.WithUser
import app.mcorg.test.postgres.DatabaseTestExtension
import io.ktor.client.HttpClient
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.patch
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.extension.ExtendWith
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
@Tag("database")
class GetAdminPageIT : WithUser() {

    @Test
    fun `Superadmin can render admin page`() = testApplication {
        val client = setup()
        val admin = createExtraUser("superadmin")

        val response = client.get("/admin") {
            addAuthCookie(this, admin)
        }

        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        assertContains(body, """aria-level="2">Users</span>""")
        assertContains(body, """aria-level="2">Worlds</span>""")
        assertContains(body, "data-table")
        assertContains(body, "admin-user-rows")
        assertContains(body, "admin-world-rows")
        assertContains(body, "pagination-info-users")
        assertContains(body, "pagination-info-worlds")
    }

    @Test
    fun `Admin page breadcrumb reads Profile then Admin`() = testApplication {
        val client = setup()
        val admin = createExtraUser("superadmin")

        val body = client.get("/admin") { addAuthCookie(this, admin) }.bodyAsText()

        val crumb = body.substringAfter("<nav class=\"breadcrumb\"").substringBefore("</nav>")
        assertTrue(crumb.contains("href=\"/profile\""), crumb)
        assertTrue(crumb.contains("breadcrumb__item--current\">Admin<"), crumb)
    }

    @Test
    fun `Admin page has no eyebrow or subtitle restating its headings`() = testApplication {
        val client = setup()
        val admin = createExtraUser("superadmin")

        val body = client.get("/admin") { addAuthCookie(this, admin) }.bodyAsText()

        listOf(
            "Admin Dashboard",
            "USER MANAGEMENT",
            "WORLD MANAGEMENT",
            "Manage users, worlds, and system settings.",
            "View and manage all users in the system.",
            "View and manage all worlds in the system.",
        ).forEach { assertFalse(body.contains(it), "admin page still says \"$it\"") }
    }

    @Test
    fun `Admin page offers no control whose endpoint does not exist`() = testApplication {
        val client = setup()
        val admin = createExtraUser("superadmin")
        createWorldOwnedByTestUser("Controls World")

        val body = client.get("/admin") { addAuthCookie(this, admin) }.bodyAsText()

        listOf("Make Admin", "Remove Admin", "Unban User", "Ban user", "Delete user", ">View<").forEach {
            assertFalse(body.contains(it), "admin page still renders \"$it\"")
        }
        assertContains(body, "hx-delete=\"/admin/worlds/")
    }

    @Test
    fun `The user-action stubs are gone`() = testApplication {
        val client = setup()
        val admin = createExtraUser("superadmin")
        val target = createExtraUser()

        listOf(
            client.patch("/admin/users/${target.id}/role") { addAuthCookie(this, admin) },
            client.patch("/admin/users/${target.id}/ban") { addAuthCookie(this, admin) },
            client.delete("/admin/users/${target.id}") { addAuthCookie(this, admin) },
        ).forEach { assertEquals(HttpStatusCode.NotFound, it.status, it.call.request.url.toString()) }
    }

    @Test
    fun `User search answers with partials for the rows and the pagination`() = testApplication {
        val client = setup()
        val admin = createExtraUser("superadmin")

        val response = client.get("/admin/users/search?query=${admin.minecraftUsername}") {
            addAuthCookie(this, admin)
        }

        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText().replace(Regex(">\\s+<"), "><")
        assertTrue(
            body.startsWith("<template hx=\"\" type=\"partial\" hx-target=\"#admin-user-rows\" hx-swap=\"outerHTML\"><tbody id=\"admin-user-rows\">"),
            body,
        )
        assertContains(body, admin.minecraftUsername)
        assertContains(body, "hx-target=\"#pagination-info-users\" hx-swap=\"innerHTML\"")
        assertFalse(body.contains("hx-swap-oob"), body)
    }

    @Test
    fun `World search answers with partials for the rows and the pagination`() = testApplication {
        val client = setup()
        val admin = createExtraUser("superadmin")
        createWorldOwnedByTestUser("Searchable Admin World")

        val response = client.get("/admin/worlds/search?query=Searchable") {
            addAuthCookie(this, admin)
        }

        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText().replace(Regex(">\\s+<"), "><")
        assertTrue(
            body.startsWith("<template hx=\"\" type=\"partial\" hx-target=\"#admin-world-rows\" hx-swap=\"outerHTML\"><tbody id=\"admin-world-rows\">"),
            body,
        )
        assertContains(body, "Searchable Admin World")
        assertContains(body, "hx-target=\"#pagination-info-worlds\" hx-swap=\"innerHTML\"")
        assertFalse(body.contains("hx-swap-oob"), body)
    }

    @Test
    fun `Superadmin who is no member deletes a world`() = testApplication {
        val client = setup()
        val admin = createExtraUser("superadmin")
        val worldId = createWorldOwnedByTestUser("Doomed Admin World")

        val response = client.delete("/admin/worlds/$worldId") { addAuthCookie(this, admin) }

        assertEquals(HttpStatusCode.OK, response.status)
        assertFalse(worldExists(worldId), "world $worldId was not deleted")
    }

    @Test
    fun `Owner who is not a superadmin cannot delete through the admin route`() = testApplication {
        val client = setup()
        val worldId = createWorldOwnedByTestUser("Kept World")

        val response = client.delete("/admin/worlds/$worldId") { addAuthCookie(this) }

        assertEquals(HttpStatusCode.NotFound, response.status)
        assertTrue(worldExists(worldId), "world $worldId was deleted by a non-superadmin")
    }

    @Test
    fun `Deleting a world that does not exist is a 404`() = testApplication {
        val client = setup()
        val admin = createExtraUser("superadmin")

        val response = client.delete("/admin/worlds/999999") { addAuthCookie(this, admin) }

        assertEquals(HttpStatusCode.NotFound, response.status)
    }

    @Test
    fun `Non-admin user gets 404 from admin page`() = testApplication {
        val client = setup()
        val plain = createExtraUser()

        val response = client.get("/admin") {
            addAuthCookie(this, plain)
        }

        assertEquals(HttpStatusCode.NotFound, response.status)
    }

    @Test
    fun `Unauthenticated request to admin redirects to sign-in`() = testApplication {
        val client = setup()

        val response = client.get("/admin")

        assertEquals(HttpStatusCode.Found, response.status)
    }

    private fun createWorldOwnedByTestUser(name: String): Int = runBlocking {
        val result = CreateWorldStep(user).process(
            CreateWorldInput(
                name = "$name ${System.nanoTime()}",
                description = "",
                version = MinecraftVersion.fromString("1.21.4"),
            )
        )
        (result as Result.Success).value
    }

    private fun worldExists(worldId: Int): Boolean = runBlocking {
        val result = DatabaseSteps.query<Int, Boolean>(
            sql = SafeSQL.select("SELECT EXISTS(SELECT 1 FROM world WHERE id = ?)"),
            parameterSetter = { statement, id -> statement.setInt(1, id) },
            resultMapper = { rs -> rs.next() && rs.getBoolean(1) },
        ).process(worldId)
        (result as Result.Success).value
    }

    private fun ApplicationTestBuilder.setup(): HttpClient {
        routing {
            install(AuthPlugin)
            with(AdminHandler()) {
                adminRoutes()
            }
        }
        return createClient { followRedirects = false }
    }
}
