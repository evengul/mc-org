package app.mcorg.presentation.handler.admin

import app.mcorg.config.CacheManager
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.auth.commonsteps.GetGlobalRolesStep
import app.mcorg.presentation.handler.AdminHandler
import app.mcorg.presentation.plugins.AuthPlugin
import app.mcorg.test.WithUser
import app.mcorg.test.postgres.DatabaseTestExtension
import io.ktor.client.HttpClient
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.put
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

/**
 * Making someone a design reviewer from the admin page (MCO-311, board RV5). The first app path
 * that writes `global_user_roles`.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
@Tag("database")
class ReviewerRoleIT : WithUser() {

    @Test
    fun `a superadmin makes a user a reviewer, and the role counts on their next request`() = testApplication {
        val client = setup()
        val admin = createExtraUser("superadmin")
        val player = createExtraUser()
        // A cached answer from before the grant: the grant has to drop it.
        runBlocking { GetGlobalRolesStep.process(player.id) }

        val response = client.put("/admin/users/${player.id}/reviewer") { addAuthCookie(this, admin) }

        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        assertContains(body, "#user-row-${player.id}")
        assertContains(body, ">Reviewer<")
        assertContains(body, "Remove ${player.minecraftUsername} as reviewer")
        // A bare <tr> in the partial: a <tbody> around it nests in the table's own and the row
        // falls out of its columns (seen at 1440 before this was pinned).
        assertContains(body, "<tr id=\"user-row-${player.id}\">")
        assertFalse(body.contains("<tbody"), body)
        assertEquals(listOf("idea_reviewer"), activeRoles(player.id))
        assertEquals(admin.id, grantedBy(player.id))
        assertTrue("idea_reviewer" in rolesAsChecked(player.id))
    }

    @Test
    fun `granting twice keeps one active row`() = testApplication {
        val client = setup()
        val admin = createExtraUser("superadmin")
        val player = createExtraUser()

        client.put("/admin/users/${player.id}/reviewer") { addAuthCookie(this, admin) }
        val again = client.put("/admin/users/${player.id}/reviewer") { addAuthCookie(this, admin) }

        assertEquals(HttpStatusCode.OK, again.status)
        assertEquals(listOf("idea_reviewer"), activeRoles(player.id))
    }

    @Test
    fun `a superadmin removes the role, and the row offers it again`() = testApplication {
        val client = setup()
        val admin = createExtraUser("superadmin")
        val reviewer = createExtraUser("idea_reviewer")
        runBlocking { GetGlobalRolesStep.process(reviewer.id) }

        val response = client.delete("/admin/users/${reviewer.id}/reviewer") { addAuthCookie(this, admin) }

        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        assertContains(body, ">Member<")
        assertContains(body, "Make reviewer")
        assertEquals(emptyList(), activeRoles(reviewer.id))
        assertFalse("idea_reviewer" in rolesAsChecked(reviewer.id))
    }

    @Test
    fun `the users table says who reviews, and a superadmin's row says Always`() = testApplication {
        val client = setup()
        val admin = createExtraUser("superadmin")
        val reviewer = createExtraUser("idea_reviewer")

        val body = client.get("/admin/users/search?query=${reviewer.minecraftUsername}") {
            addAuthCookie(this, admin)
        }.bodyAsText()
        assertContains(body, ">Reviewer<")
        assertContains(body, "Remove ${reviewer.minecraftUsername} as reviewer")

        val adminRow = client.get("/admin/users/search?query=${admin.minecraftUsername}") {
            addAuthCookie(this, admin)
        }.bodyAsText()
        assertContains(adminRow, ">Superadmin<")
        assertContains(adminRow, "admin-reviewer__always\">Always<")
        assertFalse(adminRow.contains("Make reviewer"))
    }

    @Test
    fun `a banned user's row offers no grant`() = testApplication {
        val client = setup()
        val admin = createExtraUser("superadmin")
        val banned = createExtraUser("banned")

        val body = client.get("/admin/users/search?query=${banned.minecraftUsername}") {
            addAuthCookie(this, admin)
        }.bodyAsText()

        assertContains(body, "Banned")
        assertFalse(body.contains("Make reviewer"), body)
    }

    @Test
    fun `a reviewer cannot make anyone a reviewer`() = testApplication {
        val client = setup()
        val reviewer = createExtraUser("idea_reviewer")
        val player = createExtraUser()

        val response = client.put("/admin/users/${player.id}/reviewer") { addAuthCookie(this, reviewer) }

        assertEquals(HttpStatusCode.NotFound, response.status)
        assertEquals(emptyList(), activeRoles(player.id))
    }

    @Test
    fun `an unknown user is not found and nothing is written`() = testApplication {
        val client = setup()
        val admin = createExtraUser("superadmin")

        val response = client.put("/admin/users/987654/reviewer") { addAuthCookie(this, admin) }

        assertEquals(HttpStatusCode.NotFound, response.status)
        assertEquals(emptyList(), activeRoles(987654))
    }

    private fun rolesAsChecked(userId: Int): List<String> = runBlocking {
        when (val roles = GetGlobalRolesStep.process(userId)) {
            is Result.Success -> roles.value.active
            is Result.Failure -> error("role lookup failed: $roles")
        }
    }

    private fun activeRoles(userId: Int): List<String> = runBlocking {
        val result = DatabaseSteps.query<Int, List<String>>(
            sql = SafeSQL.select("SELECT role FROM global_user_roles WHERE user_id = ? AND is_active ORDER BY role"),
            parameterSetter = { st, id -> st.setInt(1, id) },
            resultMapper = { rs -> buildList { while (rs.next()) add(rs.getString("role")) } },
        ).process(userId)
        (result as Result.Success).value
    }

    private fun grantedBy(userId: Int): Int? = runBlocking {
        val result = DatabaseSteps.query<Int, Int?>(
            sql = SafeSQL.select("SELECT granted_by FROM global_user_roles WHERE user_id = ? AND role = 'idea_reviewer' AND is_active"),
            parameterSetter = { st, id -> st.setInt(1, id) },
            resultMapper = { rs -> if (rs.next()) rs.getInt("granted_by") else null },
        ).process(userId)
        (result as Result.Success).value
    }

    private fun ApplicationTestBuilder.setup(): HttpClient {
        CacheManager.invalidateAll()
        routing {
            install(AuthPlugin)
            with(AdminHandler()) {
                adminRoutes()
            }
        }
        return createClient { followRedirects = false }
    }
}
