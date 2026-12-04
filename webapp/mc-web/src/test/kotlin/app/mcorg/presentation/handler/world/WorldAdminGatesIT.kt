package app.mcorg.presentation.handler.world

import app.mcorg.config.CacheManager
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.domain.model.user.Role
import app.mcorg.domain.model.user.TokenProfile
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.world.CreateWorldInput
import app.mcorg.pipeline.world.CreateWorldStep
import app.mcorg.presentation.handler.WorldHandler
import app.mcorg.presentation.plugins.AuthPlugin
import app.mcorg.test.WithUser
import app.mcorg.test.postgres.DatabaseTestExtension
import io.ktor.client.HttpClient
import io.ktor.client.request.forms.MultiPartFormDataContent
import io.ktor.client.request.forms.formData
import io.ktor.client.request.get
import io.ktor.client.request.patch
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.extension.ExtendWith
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Who may do what to a world, through the routing production builds (`WorldHandler`), not a
 * hand-made copy of it: a gate that lives on a route is only tested by mounting that route.
 *
 * Creating a project is admin-only: each way of doing it is refused to a plain member and lets
 * an admin through. Inside a project a member does what an admin does (docs-business, "Admin is
 * for the real hard stuff"), so those routes are pinned open, since a plugin installed one node
 * too high would gate them too (MCO-626).
 */
@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class WorldAdminGatesIT : WithUser() {

    private var worldId = 0
    private var projectId = 0
    private lateinit var admin: TokenProfile
    private lateinit var member: TokenProfile

    @BeforeAll
    fun setup() {
        worldId = runBlocking {
            (CreateWorldStep(user).process(
                CreateWorldInput(name = "Admin Gates World", description = "", version = MinecraftVersion.fromString("1.21.4"))
            ) as Result.Success).value
        }
        projectId = insertProject("Gated Project")
        admin = createExtraUser("gates-admin")
        addWorldMember(admin.id, Role.ADMIN)
        member = createExtraUser("gates-member")
        addWorldMember(member.id, Role.MEMBER)
    }

    // ---- POST /projects ------------------------------------------------------------------

    @Test
    fun `a member cannot create a project`() = testApplication {
        val client = setupRoutes()
        val before = countProjects()

        val response = client.post("/worlds/$worldId/projects") {
            addAuthCookie(this, member)
            form("name=Member Project")
        }

        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertEquals(before, countProjects())
    }

    @Test
    fun `an admin creates a project`() = testApplication {
        val client = setupRoutes()
        val before = countProjects()

        val response = client.post("/worlds/$worldId/projects") {
            addAuthCookie(this, admin)
            form("name=Admin Project")
        }

        assertEquals(HttpStatusCode.SeeOther, response.status)
        assertEquals(before + 1, countProjects())
    }

    // ---- POST /projects/from-schematic[/review] --------------------------------------------

    @Test
    fun `a member cannot open a schematic review`() = testApplication {
        val client = setupRoutes()

        val response = client.post("/worlds/$worldId/projects/from-schematic/review") {
            addAuthCookie(this, member)
            setBody(schematic())
        }

        assertEquals(HttpStatusCode.Forbidden, response.status)
    }

    @Test
    fun `an admin gets past the gate on a schematic review`() = testApplication {
        val client = setupRoutes()

        val response = client.post("/worlds/$worldId/projects/from-schematic/review") {
            addAuthCookie(this, admin)
            setBody(schematic())
        }

        assertPassedGate(response)
    }

    @Test
    fun `a member cannot create a project from a schematic`() = testApplication {
        val client = setupRoutes()
        val before = countProjects()

        val response = client.post("/worlds/$worldId/projects/from-schematic") {
            addAuthCookie(this, member)
            form("name=Member Schematic")
        }

        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertEquals(before, countProjects())
    }

    @Test
    fun `an admin gets past the gate on creating from a schematic`() = testApplication {
        val client = setupRoutes()

        val response = client.post("/worlds/$worldId/projects/from-schematic") {
            addAuthCookie(this, admin)
            form("name=Admin Schematic")
        }

        assertPassedGate(response)
    }

    // ---- POST /projects/farm -----------------------------------------------------------

    @Test
    fun `a member cannot record a farm`() = testApplication {
        val client = setupRoutes()
        val before = countProjects()

        val response = client.post("/worlds/$worldId/projects/farm") {
            addAuthCookie(this, member)
            form("farmName=Member Farm&productions[minecraft:bamboo]=10")
        }

        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertEquals(before, countProjects())
    }

    @Test
    fun `an admin gets past the gate on recording a farm`() = testApplication {
        val client = setupRoutes()

        val response = client.post("/worlds/$worldId/projects/farm") {
            addAuthCookie(this, admin)
            form("farmName=Admin Farm&productions[minecraft:bamboo]=10")
        }

        assertPassedGate(response)
    }

    // ---- inside a project, a member does what an admin does --------------------------------
    // docs-business, "Admin is for the real hard stuff": these are project work, not world work.

    @Test
    fun `a member renames, moves and pauses a project`() = testApplication {
        val client = setupRoutes()
        val target = insertProject("Member Edits This")

        val rename = client.patch("/worlds/$worldId/projects/$target/meta") {
            addAuthCookie(this, member)
            form("name=Member Renamed&x=7&z=9")
        }
        val move = rename
        val start = client.patch("/worlds/$worldId/projects/$target/meta/state") {
            addAuthCookie(this, member)
            form("state=PAUSED")
        }

        assertEquals(HttpStatusCode.OK, rename.status)
        assertEquals(HttpStatusCode.OK, move.status)
        assertEquals(HttpStatusCode.OK, start.status)
        assertEquals("Member Renamed", projectColumn("name", target))
        assertEquals("7", projectColumn("location_x", target))
        assertEquals("PAUSED", projectColumn("state", target))
        // The world's project count is asserted elsewhere in this class; do not leave a second one behind.
        deleteProject(target)
    }

    @Test
    fun `a member is drawn the one Edit form for name and location`() = testApplication {
        val client = setupRoutes()

        val page = client.get("/worlds/$worldId/projects/$projectId") { addAuthCookie(this, member) }.bodyAsText()

        assertTrue(page.contains("project-heading__edit"), "a member is not offered Edit")
        assertTrue(page.contains("hx-patch=\"/worlds/$worldId/projects/$projectId/meta\""), "a member is not given the form")
    }

    @Test
    fun `a member gets past the gate on replacing a project's resources from a schematic`() = testApplication {
        val client = setupRoutes()

        val response = client.post("/worlds/$worldId/projects/$projectId/resources/from-schematic") {
            addAuthCookie(this, member)
            setBody(schematic())
        }

        assertPassedGate(response)
    }

    @Test
    fun `a member still reads the project's settings`() = testApplication {
        val client = setupRoutes()

        val response = client.get("/worlds/$worldId/projects/$projectId/settings") { addAuthCookie(this, member) }

        assertEquals(HttpStatusCode.OK, response.status)
    }

    // ---- the danger zones (MCO-730) ------------------------------------------------------

    @Test
    fun `an admin's project settings end in Delete project with one sentence and no box`() = testApplication {
        val client = setupRoutes()

        val body = client.get("/worlds/$worldId/projects/$projectId/settings") { addAuthCookie(this, admin) }.bodyAsText()

        assertTrue(body.contains("danger-zone__title\" role=\"heading\" aria-level=\"2\">Delete project<"), "heading is the verb")
        assertTrue(body.contains("Nothing else goes with it."), "the gated project has no resources, tasks or outputs")
        assertFalse(body.contains("Danger Zone"))
        assertFalse(body.contains("no going back"))
    }

    @Test
    fun `the owner's world settings end in Delete world with the real counts`() = testApplication {
        val client = setupRoutes()

        val body = client.get("/worlds/$worldId/settings") { addAuthCookie(this) }.bodyAsText()

        assertTrue(body.contains(">Delete world<"))
        // One project, and the owner, an admin and a member can open the world.
        assertTrue(
            body.contains("Its 1 project and its tasks and resources go with it, for all 3 members."),
            body.substringAfter("danger-zone__sentence").take(200),
        )
        assertFalse(body.contains("Danger Zone"))
    }

    // ---- what each of them is shown ------------------------------------------------------

    @Test
    fun `the roadmap offers a member no way to create a project`() = testApplication {
        val client = setupRoutes()

        val memberPage = client.get("/worlds/$worldId/roadmap") { addAuthCookie(this, member) }.bodyAsText()
        val adminPage = client.get("/worlds/$worldId/roadmap") { addAuthCookie(this, admin) }.bodyAsText()

        listOf("create-project-modal", "schematic-project-modal", "record-farm-modal").forEach { id ->
            assertFalse(memberPage.contains("id=\"$id\""), "a member is drawn #$id")
            assertTrue(adminPage.contains("id=\"$id\""), "an admin is not drawn #$id")
        }
    }

    @Test
    fun `an empty world tells a member who adds its projects, with no doors`() = testApplication {
        val client = setupRoutes()
        val emptyWorld = runBlocking {
            (CreateWorldStep(user).process(
                CreateWorldInput(name = "Empty Gates World", description = "", version = MinecraftVersion.fromString("1.21.4"))
            ) as Result.Success).value
        }
        addWorldMember(member.id, Role.MEMBER, emptyWorld)

        val page = client.get("/worlds/$emptyWorld/roadmap") { addAuthCookie(this, member) }.bodyAsText()

        assertTrue(page.contains("The admins of this world add its projects."), page)
        assertFalse(page.contains("np-menu__door"), "a member is drawn a create door")
        assertFalse(page.contains("empty-state-card"), "a member is offered a create or an import they cannot make")
    }

    @Test
    fun `the project page offers a member the schematic upload and the meta editors`() = testApplication {
        val client = setupRoutes()

        val response = client.get("/worlds/$worldId/projects/$projectId") { addAuthCookie(this, member) }
        val page = response.bodyAsText()
        // The schematic upload is on the checklist page's edit mode (MCO-740).
        val editor = client.get("/worlds/$worldId/projects/$projectId/checklist?edit=1") { addAuthCookie(this, member) }

        assertEquals(HttpStatusCode.OK, response.status)
        assertTrue(editor.bodyAsText().contains("resource-schematic-modal"), "a member is not drawn the schematic upload")
        assertTrue(page.contains("project-heading__edit"), "a member is not drawn the Edit button")
    }

    // ---- POST settings/members/invitations -------------------------------------------

    @Test
    fun `a member cannot invite anyone`() = testApplication {
        val client = setupRoutes()
        val invitee = createExtraUser("gates-invitee")

        val response = client.post("/worlds/$worldId/settings/members/invitations") {
            addAuthCookie(this, member)
            form("toUsername=${invitee.minecraftUsername}&role=MEMBER")
        }

        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertEquals(0, countInvites(invitee.id))
    }

    @Test
    fun `an admin invites someone`() = testApplication {
        val client = setupRoutes()
        val invitee = createExtraUser("gates-invitee-ok")

        val response = client.post("/worlds/$worldId/settings/members/invitations") {
            addAuthCookie(this, admin)
            form("toUsername=${invitee.minecraftUsername}&role=MEMBER")
        }

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(1, countInvites(invitee.id))
    }

    // ---- helpers --------------------------------------------------------------------

    private fun countInvites(toUserId: Int): Int = runBlocking {
        val result = DatabaseSteps.query<Int, Int>(
            sql = SafeSQL.select("SELECT COUNT(*) FROM invites WHERE world_id = ? AND to_user_id = ?"),
            parameterSetter = { stmt, id -> stmt.setInt(1, worldId); stmt.setInt(2, id) },
            resultMapper = { rs -> rs.next(); rs.getInt(1) },
        ).process(toUserId)
        (result as Result.Success).value
    }

    private fun ApplicationTestBuilder.setupRoutes(): HttpClient {
        routing {
            install(AuthPlugin)
            with(WorldHandler()) { worldRoutes() }
        }
        return createClient { followRedirects = false }
    }

    /** Through the role gate: whatever the handler made of the request, it was not refused for who sent it. */
    private suspend fun assertPassedGate(response: HttpResponse) {
        assertNotEquals(HttpStatusCode.Forbidden, response.status, "an admin was refused")
    }

    private fun io.ktor.client.request.HttpRequestBuilder.form(body: String) {
        contentType(ContentType.Application.FormUrlEncoded)
        setBody(body)
    }

    /** Not a real schematic: the gate decides before anything parses the file. */
    private fun schematic() = MultiPartFormDataContent(formData {
        append("schematicFile", "not a schematic".toByteArray(), Headers.build {
            append(HttpHeaders.ContentDisposition, "form-data; name=\"schematicFile\"; filename=\"x.litematic\"")
        })
    })

    private fun insertProject(name: String): Int = runBlocking {
        val result = DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                "INSERT INTO projects (name, world_id, description, stage, state, location_x, location_y, location_z, location_dimension) " +
                    "VALUES (?, ?, '', 'PLANNING', 'OPEN', 0, 0, 0, 'OVERWORLD') RETURNING id"
            ),
            parameterSetter = { stmt, _ ->
                stmt.setString(1, name)
                stmt.setInt(2, worldId)
            }
        ).process(Unit)
        (result as Result.Success).value
    }

    private fun deleteProject(id: Int) = runBlocking {
        DatabaseSteps.update<Int>(
            sql = SafeSQL.delete("DELETE FROM projects WHERE id = ?"),
            parameterSetter = { stmt, projectId -> stmt.setInt(1, projectId) },
        ).process(id)
    }

    private fun countProjects(): Int = runBlocking {
        val result = DatabaseSteps.query<Int, Int>(
            sql = SafeSQL.select("SELECT COUNT(*) FROM projects WHERE world_id = ?"),
            parameterSetter = { stmt, id -> stmt.setInt(1, id) },
            resultMapper = { rs -> rs.next(); rs.getInt(1) },
        ).process(worldId)
        (result as Result.Success).value
    }

    private fun projectColumn(column: String, id: Int = projectId): String = runBlocking {
        val sql = when (column) {
            "name" -> SafeSQL.select("SELECT name FROM projects WHERE id = ?")
            "state" -> SafeSQL.select("SELECT state FROM projects WHERE id = ?")
            "location_x" -> SafeSQL.select("SELECT location_x FROM projects WHERE id = ?")
            else -> error("unknown column $column")
        }
        val result = DatabaseSteps.query<Int, String>(
            sql = sql,
            parameterSetter = { stmt, projectId -> stmt.setInt(1, projectId) },
            resultMapper = { rs -> rs.next(); rs.getString(1) },
        ).process(id)
        (result as Result.Success).value
    }

    private fun addWorldMember(userId: Int, role: Role, worldId: Int = this.worldId) = runBlocking {
        DatabaseSteps.update<Unit>(
            SafeSQL.insert("INSERT INTO world_members (user_id, world_id, display_name, world_role) VALUES (?, ?, ?, ?)"),
            parameterSetter = { stmt, _ ->
                stmt.setInt(1, userId)
                stmt.setInt(2, worldId)
                stmt.setString(3, "member-$userId")
                stmt.setInt(4, role.level)
            }
        ).process(Unit)
        CacheManager.onMemberAdded(userId, worldId)
        CacheManager.worldMemberRole.asMap().keys
            .filter { it.startsWith("$userId:$worldId:") }
            .forEach { CacheManager.worldMemberRole.invalidate(it) }
    }
}
